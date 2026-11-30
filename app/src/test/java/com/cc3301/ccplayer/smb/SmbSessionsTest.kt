package com.cc3301.ccplayer.smb

import com.cc3301.ccplayer.diagnostics.DiagnosticsLog
import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaSourceException
import com.cc3301.ccplayer.streaming.ByteSource
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import java.io.IOException
import java.util.concurrent.TimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbSessionsTest {

    private val connector = FakeSmbConnector()

    private val target = SmbTarget(
        host = "nas",
        port = 445,
        share = "media",
        path = "电影.mkv",
        username = "cc",
        password = "secret",
    )

    private val payload = ByteArray(4096) { (it % 241).toByte() }

    @Test
    fun `目录浏览、封面与播放共用同一条会话`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)

        sessions.use(target) { connection -> connection.list("") }
        sessions.openRead(target).close()
        sessions.use(target) { connection -> connection.list("") }

        assertEquals("只握过一次手", 1, connector.shares.size)
        assertEquals("复用时各做一次存活确认", 2, connector.pings)
    }

    @Test
    fun `新建的会话不做存活确认，复用前才做`() = runTest {
        val sessions = SmbSessions(connector)

        sessions.probe(target)
        assertEquals(0, connector.pings)

        sessions.probe(target)
        assertEquals(1, connector.pings)
        assertEquals("存活确认一次往返的上限", 700L, connector.lastPingTimeout)
        assertEquals(1, connector.shares.size)
    }

    @Test
    fun `存活确认判出非成功状态码时作废并按新会话重建一次`() = runTest {
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        connector.pingFailure = aliveCheckStatusFailure()

        sessions.probe(target)

        assertEquals("作废后重连一次", 2, connector.shares.size)
        assertEquals("只作废这一条会话", listOf("media"), connector.closedShares)
        assertEquals("共享传输沿用", 1, connector.transports.size)
    }

    @Test
    fun `传输类读失败只作废会话，把原失败抛给调用方`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val source = sessions.openRead(target)
        val broken = MediaSourceException(MediaFailure.Unreachable, "传输中断")
        connector.readFailure = broken

        val failure = runCatching { source.readAt(0, ByteArray(16), 0, 16) }.exceptionOrNull()

        assertEquals("原失败原样抛出", broken, failure)
        assertEquals("不再有第二次握手", 1, connector.shares.size)
        assertEquals("只作废这一条会话", listOf("media"), connector.closedShares)
        assertEquals("只打开过一个句柄", 1, connector.allHandles.size)
    }

    @Test
    fun `作废后的下一次取用重新建连`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val source = sessions.openRead(target)
        connector.readFailure = MediaSourceException(MediaFailure.Unreachable, "传输中断")
        runCatching { source.readAt(0, ByteArray(16), 0, 16) }

        connector.readFailure = null
        val reopened = sessions.openRead(target)
        val buffer = ByteArray(16)
        val read = reopened.readAt(0, buffer, 0, buffer.size)

        assertArrayEquals("重取由下一次请求完成", payload.copyOfRange(0, 16), buffer)
        assertEquals(16, read)
        assertEquals("第二次握手只发生在这里", 2, connector.shares.size)
        reopened.close()
    }

    @Test
    fun `读停滞不在这里重连`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val source = sessions.openRead(target)
        // smbj 把单次读的等待超时包进传输异常，根因是 java.util.concurrent.TimeoutException。
        val stalled = TransportException(TimeoutException("读超时"))
        connector.readFailure = stalled

        val failure = runCatching { source.readAt(0, ByteArray(16), 0, 16) }.exceptionOrNull()

        assertEquals(stalled, failure)
        assertEquals("停滞类由回环层打陈旧标记后重取该段", 1, connector.shares.size)
    }

    @Test
    fun `读取的业务失败不作废会话`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val source = sessions.openRead(target)
        connector.readFailure = MediaSourceException(MediaFailure.NotFound, "文件已被删除")

        runCatching { source.readAt(0, ByteArray(16), 0, 16) }

        assertEquals("业务失败不重连", 1, connector.shares.size)
    }

    @Test
    fun `打开路径不存在时不作废会话`() = runTest {
        connector.addFile("media", "还在.mkv", payload)
        val sessions = SmbSessions(connector)

        val missing = runCatching { sessions.openRead(target) }.exceptionOrNull()
        sessions.openRead(target.copy(path = "还在.mkv")).close()

        assertEquals(MediaFailure.NotFound, (missing as MediaSourceException).failure)
        assertEquals("路径不存在不重连", 1, connector.shares.size)
    }

    @Test
    fun `列表遇停滞也作废会话后重连重发一次`() = runTest {
        connector.listFailure = TransportException(TimeoutException("读超时"))
        val sessions = SmbSessions(connector)

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        assertEquals("列表没有上层重取，这里必须补一次", 2, connector.shares.size)
        assertEquals("两条都作废", 2, connector.closedShares.size)
    }

    @Test
    fun `建立失败时打开句柄只建一次会话`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        connector.failure = MediaSourceException(MediaFailure.Unreachable, "连不上")
        val sessions = SmbSessions(connector)

        val failure = runCatching { sessions.openRead(target) }.exceptionOrNull()

        assertTrue("建立失败原样抛出", failure is MediaSourceException)
        assertEquals("建立不在重发范围", 1, connector.connectAttempts)
    }

    @Test
    fun `先关读源再收到迟到的停滞失败，会话仍被关`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector, scope = this, idleMillis = 1_000)
        val source = sessions.openRead(target)
        // 这次读会失败，但句柄与引用已经先一步交还。
        connector.readFailure = TransportException(TimeoutException("读超时"))
        source.close()

        runCatching { source.readAt(0, ByteArray(16), 0, 16) }

        // 迟到的作废不再碰会话表：连接交给闲置回收，不在这里当场关。
        assertTrue("迟到的作废不摘会话", connector.closedShares.isEmpty())
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(listOf("media"), connector.closedShares)
    }

    @Test
    fun `会话建立失败不重发`() = runTest {
        connector.failure = MediaSourceException(MediaFailure.Unreachable, "连不上")
        val sessions = SmbSessions(connector)

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        assertEquals("建立只尝试一次", 1, connector.connectAttempts)
    }

    @Test
    fun `重发再次失败同样作废会话`() = runTest {
        connector.listFailure = MediaSourceException(MediaFailure.Unreachable, "断网")
        val sessions = SmbSessions(connector)

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        assertEquals("两次尝试各建一条会话", 2, connector.shares.size)
        assertEquals("两条都作废", 2, connector.closedShares.size)
    }

    @Test
    fun `请求被取消时不摘掉健康会话`() = runTest {
        val sessions = SmbSessions(connector)
        sessions.probe(target)

        val request = launch { sessions.use(target) { awaitCancellation() } }
        runCurrent()
        request.cancelAndJoin()

        assertTrue("取消不是会话失效", connector.closedShares.isEmpty())
        sessions.probe(target)
        assertEquals(1, connector.shares.size)
    }

    @Test
    fun `会话建立超出预算时报失败`() = runTest {
        connector.connectDelayMillis = 6_000
        val sessions = SmbSessions(connector, scope = this)

        val failure = runCatching { sessions.probe(target) }.exceptionOrNull()

        assertEquals(MediaFailure.Unreachable, (failure as MediaSourceException).failure)
        assertEquals("预算到点就放弃，不再重试一次建立", 1, connector.connectAttempts)
    }

    @Test
    fun `并发建连最终收敛到一条会话`() = runBlocking {
        val sessions = SmbSessions(connector)
        val arrived = CountDownLatch(2)
        val gate = CountDownLatch(1)
        connector.duringConnect = {
            arrived.countDown()
            gate.await()
        }
        val first = thread { runBlocking { sessions.probe(target) } }
        val second = thread { runBlocking { sessions.probe(target) } }
        assertTrue("两条建连都开始了", arrived.await(5, TimeUnit.SECONDS))
        gate.countDown()
        first.join(5_000)
        second.join(5_000)
        connector.duringConnect = null

        assertEquals("先登记的留下", 1, connector.closedShares.size)
        sessions.probe(target)
        assertEquals("之后只复用同一条会话", 2, connector.shares.size)
    }

    @Test
    fun `闲置且没有引用时关闭，下次取用懒重建`() = runTest {
        val sessions = SmbSessions(connector, scope = this, idleMillis = 1_000)
        sessions.probe(target)

        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(listOf("media"), connector.closedShares)

        sessions.probe(target)
        assertEquals("懒重建", 2, connector.shares.size)
    }

    @Test
    fun `还有读句柄在用时闲置计时不关会话`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector, scope = this, idleMillis = 1_000)
        val source = sessions.openRead(target)

        advanceTimeBy(2_000)
        runCurrent()
        assertTrue("句柄没关就不许回收", connector.closedShares.isEmpty())

        source.close()
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(listOf("media"), connector.closedShares)
    }

    @Test
    fun `会话表超过上限时关掉最久未用的`() = runTest {
        val sessions = SmbSessions(connector, maxSessions = 1)

        sessions.probe(target)
        sessions.probe(target.copy(share = "剧集"))

        assertEquals(listOf("media"), connector.closedShares)
    }

    @Test
    fun `同一服务器的不同共享共用一条传输`() = runTest {
        val sessions = SmbSessions(connector)

        sessions.probe(target)
        sessions.probe(target.copy(share = "剧集"))

        assertEquals("两条会话", 2, connector.shares.size)
        assertEquals("一条传输", 1, connector.transports.size)
    }

    @Test
    fun `会话失效只重建会话，传输沿用`() = runTest {
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        connector.pingFailure = sessionLostFailure()

        sessions.probe(target)

        assertEquals("会话重建一次", 2, connector.shares.size)
        assertEquals("传输继续用", 1, connector.transports.size)
        assertTrue("传输没被换掉", connector.closedTransports.isEmpty())
    }

    @Test
    fun `封面取用遇存活确认判出读超时只重建会话，不作废共享传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val diagnostics = RecordingDiagnostics()
        val sessions = SmbSessions(connector, diagnostics)
        sessions.probe(target)
        connector.pingFailure = TransportException(TimeoutException("读超时"))

        sessions.openRead(target).close()

        assertEquals("本次取用重建一条会话", 2, connector.shares.size)
        assertEquals("共享传输沿用", 1, connector.transports.size)
        assertTrue("共享传输没被作废", connector.closedTransports.isEmpty())
        assertTrue(
            "重建日志不出现换传输",
            diagnostics.messages.none { "换传输" in it },
        )
        assertTrue(
            "不出现传输作废",
            diagnostics.messages.none { "传输作废" in it },
        )
    }

    @Test
    fun `封面取用遇存活确认判出连接已断时淘汰共享传输并换传输重建`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        connector.pingFailure = TransportException(IOException("连接已断"))

        sessions.openRead(target).close()

        assertEquals("本次取用在新传输上重建会话", 2, connector.shares.size)
        assertEquals("换了一条传输", 2, connector.transports.size)
        assertEquals("旧传输作废并断开", listOf("nas:445"), connector.closedTransports)
    }

    @Test
    fun `存活确认判出连接已断时淘汰共享传输并换传输重建`() = runTest {
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        connector.pingFailure = TransportException(IOException("连接已断"))

        sessions.probe(target)

        assertEquals("换了一条传输", 2, connector.transports.size)
        assertEquals("旧传输作废并断开", listOf("nas:445"), connector.closedTransports)
        assertEquals("会话建在新传输上", 2, connector.shares.size)
    }

    @Test
    fun `存活确认失败后同一传输上的真实读写失败仍然换传输`() = runTest {
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        connector.pingFailure = TransportException(TimeoutException("读超时"))
        sessions.probe(target)
        connector.pingFailure = null
        connector.listFailure = TransportException(IOException("写不出去"))
        connector.listFailureTimes = 1

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        assertEquals("换了一条传输", 2, connector.transports.size)
        assertEquals("旧传输作废", listOf("nas:445"), connector.closedTransports)
    }

    @Test
    fun `作废的传输建连建不起来时，会话与作废传输照样关得掉`() = runTest {
        connector.addFile("剧集", "第一集.mkv", payload)
        val sessions = SmbSessions(connector, scope = this, idleMillis = 1_000)
        sessions.probe(target)
        // 同一传输上的另一条会话撞上本地传输失效：传输退出共享表，这条会话随之作废。
        val cover = sessions.openRead(target.copy(share = "剧集", path = "第一集.mkv"))
        connector.readFailure = TransportException(TimeoutException("读超时"))
        runCatching { cover.readAt(0, ByteArray(16), 0, 16) }

        // 下一次取用要新建传输：旧传输已作废，新建连不上。
        connector.failure = MediaSourceException(MediaFailure.Unreachable, "连不上")
        runCatching { sessions.probe(target) }

        connector.failure = null
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals("两条会话都关掉", listOf("剧集", "media"), connector.closedShares)
        assertEquals("作废的传输在最后一个引用交还后关闭", listOf("nas:445"), connector.closedTransports)
    }

    @Test
    fun `本地传输失效换掉故障服务器端口的传输`() = runTest {
        connector.listFailure = TransportException(IOException("写不出去"))
        val sessions = SmbSessions(connector)

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        assertEquals("重发建在新传输上", 2, connector.transports.size)
        assertTrue("旧传输关掉", connector.transports[0].closed)
    }

    @Test
    fun `换传输只影响故障的服务器端口`() = runTest {
        val other = target.copy(host = "别的服务器", share = "剧集")
        connector.addDirectory("media", "", fileEntry("电影.mkv"))
        connector.addDirectory("剧集", "", fileEntry("第一集.mkv"))
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        sessions.probe(other)
        connector.listFailure = TransportException(IOException("写不出去"))
        runCatching { sessions.use(target) { connection -> connection.list("") } }

        connector.listFailure = null
        sessions.probe(other)

        assertTrue("故障服务器的旧传输关掉", connector.transports[0].closed)
        assertEquals("另一台服务器的传输还在", false, connector.transports[1].closed)
    }

    @Test
    fun `本地半死传输不会被重建的会话继续复用`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val source = sessions.openRead(target)
        connector.readFailure = TransportException(IOException("写不出去"))
        runCatching { source.readAt(0, ByteArray(16), 0, 16) }

        connector.readFailure = null
        sessions.openRead(target).close()

        assertEquals("下一次取用建在新传输上", 2, connector.transports.size)
        assertEquals("旧传输作废", listOf("nas:445"), connector.closedTransports)
    }

    @Test
    fun `表里已有的传输连接已断时取用淘汰它并新建`() = runTest {
        val sessions = SmbSessions(connector, scope = this)
        sessions.probe(target)
        connector.transports[0].writable = false

        sessions.probe(target.copy(share = "剧集"))

        assertEquals("已断的传输不再复用", 2, connector.transports.size)
        assertEquals("会话建在新传输上", 2, connector.shares.size)
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue("旧传输在最后一条会话关掉后断开", connector.transports[0].closed)
    }

    @Test
    fun `播放持有读取租约时连接已断的传输仍被淘汰`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector, scope = this)
        val playback = sessions.openPlaybackRead(target)
        connector.transports[0].writable = false

        sessions.probe(target)

        assertEquals("已断的传输不因播放租约继续复用", 2, connector.transports.size)
        assertTrue("新传输接着用", !connector.transports[1].closed)
        playback.close()
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue("播放交还后旧传输断开", connector.transports[0].closed)
    }

    @Test
    fun `播放持有读取租约时浏览操作不关也不换共享传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val playback = sessions.openPlaybackRead(target)
        connector.listFailure = TransportException(TimeoutException("读超时"))
        var requests = 0
        var sessionsWhileBrowsing = 0
        connector.duringList = {
            connector.duringList = null
            sessionsWhileBrowsing = connector.liveSessions
        }

        val failure = runCatching {
            sessions.use(target) { connection ->
                requests++
                connection.list("")
            }
        }.exceptionOrNull()

        assertTrue("失败原样交给调用方", failure is TransportException)
        assertTrue("不换传输", connector.transports.size == 1)
        assertTrue("不关传输", connector.closedTransports.isEmpty())
        assertEquals("只重发一次", 2, requests)
        assertEquals("浏览侧新建自己的会话，播放那条照常在用", 2, sessionsWhileBrowsing)

        connector.listFailure = null
        playback.close()
    }

    @Test
    fun `没有播放读取租约时浏览操作可以重建传输`() = runTest {
        connector.addDirectory("media", "", fileEntry("电影.mkv"))
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        connector.listFailure = TransportException(IOException("写不出去"))

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        assertEquals("换了一条传输", 2, connector.transports.size)
        assertTrue("旧传输关掉", connector.transports[0].closed)
    }

    @Test
    fun `播放自己的故障流程可以换掉这条传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val playback = sessions.openPlaybackRead(target)
        connector.readFailure = TransportException(IOException("写不出去"))

        runCatching { playback.readAt(0, ByteArray(16), 0, 16) }

        assertEquals("传输作废并关闭", listOf("nas:445"), connector.closedTransports)

        connector.readFailure = null
        sessions.openPlaybackRead(target).close()

        assertEquals("下一次播放读建新传输", 2, connector.transports.size)
    }

    @Test
    fun `播放持有读取租约时封面读取失败不关也不换共享传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        val cover = sessions.openRead(target)
        val playback = sessions.openPlaybackRead(target)
        connector.readFailure = TransportException(TimeoutException("读超时"))

        runCatching { cover.readAt(0, ByteArray(16), 0, 16) }

        assertEquals("不换传输", 1, connector.transports.size)
        assertTrue("不关传输", connector.closedTransports.isEmpty())

        playback.close()
    }

    @Test
    fun `播放读取租约随句柄关闭一起交还`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        sessions.openPlaybackRead(target).close()
        var sessionsWhileBrowsing = 0
        connector.duringList = {
            connector.duringList = null
            sessionsWhileBrowsing = connector.liveSessions
        }
        connector.listFailure = TransportException(IOException("写不出去"))

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        assertEquals("会话级标记还了，浏览侧复用同一条会话", 1, sessionsWhileBrowsing)
        assertEquals("服务器端口级标记还了，浏览操作能换传输", 2, connector.transports.size)
    }

    @Test
    fun `播放持有读取租约时探测遇存活确认读超时不换共享传输`() = runTest {
        connector.addFile("剧集", "第一集.mkv", payload)
        val sessions = SmbSessions(connector)
        val playback = sessions.openPlaybackRead(target.copy(share = "剧集", path = "第一集.mkv"))
        sessions.probe(target)

        connector.pingFailure = TransportException(TimeoutException("读超时"))
        sessions.probe(target)

        assertEquals("不换传输", 1, connector.transports.size)
        assertTrue("不关传输", connector.closedTransports.isEmpty())

        playback.close()
    }

    @Test
    fun `播放持有读取租约时探测遇存活确认判出连接已断仍淘汰共享传输`() = runTest {
        connector.addFile("剧集", "第一集.mkv", payload)
        val sessions = SmbSessions(connector)
        val playback = sessions.openPlaybackRead(target.copy(share = "剧集", path = "第一集.mkv"))
        sessions.probe(target)

        connector.pingFailure = TransportException(IOException("连接已断"))
        sessions.probe(target)

        assertEquals("已断的传输照样淘汰", 2, connector.transports.size)

        playback.close()
    }

    @Test
    fun `重发再次遇本地传输失效时淘汰新传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        connector.listFailure = TransportException(IOException("写不出去"))
        val sessions = SmbSessions(connector)
        var preview: ByteSource? = null
        var lists = 0
        connector.duringList = {
            lists++
            // 重发那一次列举期间另有一份读取占着同一条会话，传输不会因引用归零被顺带关掉。
            if (lists == 2) preview = sessions.openRead(target)
        }

        runCatching { sessions.use(target) { connection -> connection.list("") } }

        connector.duringList = null
        connector.listFailure = null
        sessions.probe(target)

        assertEquals("下一次取用建新传输，不复用已证实失效的那条", 3, connector.transports.size)
        preview?.close()
    }

    @Test
    fun `打开句柄重开再次遇本地传输失效时淘汰新传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        connector.openReadFailure = MediaSourceException(MediaFailure.Unreachable, "链路断了")
        val sessions = SmbSessions(connector)
        var opens = 0
        connector.duringOpenRead = {
            opens++
            // 重开那一次另有一条会话挂在同一条传输上，传输不会因引用归零被顺带关掉。
            if (opens == 2) sessions.probe(target.copy(share = "剧集"))
        }

        runCatching { sessions.openRead(target) }

        connector.duringOpenRead = null
        connector.openReadFailure = null
        sessions.probe(target)

        assertEquals("下一次取用建新传输，不复用已证实失效的那条", 3, connector.transports.size)
    }

    @Test
    fun `重发第二次失败时播放已持有读取租约则不关共享传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        connector.listFailure = TransportException(IOException("写不出去"))
        val sessions = SmbSessions(connector)
        var playback: ByteSource? = null
        var lists = 0
        connector.duringList = {
            lists++
            if (lists == 2) playback = sessions.openPlaybackRead(target)
        }

        val failure = runCatching { sessions.use(target) { connection -> connection.list("") } }.exceptionOrNull()

        assertTrue("失败原样交给调用方", failure is TransportException)
        assertEquals("只关第一次的传输", listOf("nas:445"), connector.closedTransports)
        assertEquals("播放用的那条不关", false, connector.transports[1].closed)
        playback?.close()
    }

    @Test
    fun `认证遇连接已断时淘汰这条传输，下一次取用重新建连`() = runTest {
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        connector.shareFailure = TransportException(IOException("连接已断"))

        runCatching { sessions.probe(target.copy(share = "剧集")) }

        assertEquals("这次失败不重发", 1, connector.transports.size)

        connector.shareFailure = null
        sessions.probe(target.copy(share = "剧集"))

        assertEquals("故障传输已淘汰，下一次取用重新建连", 2, connector.transports.size)
    }

    @Test
    fun `认证失败不作废也不重建`() = runTest {
        connector.addDirectory("media", "", fileEntry("电影.mkv"))
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        val denied = MediaSourceException(MediaFailure.Authentication, "凭据被拒")
        connector.listFailure = denied

        val failure = runCatching { sessions.use(target) { connection -> connection.list("") } }.exceptionOrNull()

        assertEquals(denied, failure)
        assertEquals("不重发", 1, connector.shares.size)
        assertTrue("不换传输", connector.closedTransports.isEmpty())
        assertEquals("不作废会话", emptyList<String>(), connector.closedShares)
    }

    @Test
    fun `闲置回收只关本会话，传输留给仍在用的会话`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        connector.addFile("剧集", "第一集.mkv", payload)
        val sessions = SmbSessions(connector, scope = this, idleMillis = 1_000)
        val held = sessions.openRead(target.copy(share = "剧集", path = "第一集.mkv"))
        sessions.probe(target)

        advanceTimeBy(1_001)
        runCurrent()

        assertEquals("电影会话闲置关闭", listOf("media"), connector.closedShares)
        assertTrue("传输还被剧集会话用着", connector.closedTransports.isEmpty())

        held.close()
        advanceTimeBy(1_001)
        runCurrent()
        // 会话关掉后传输还要走完闲置宽限才断开。
        assertTrue("宽限内不断开", connector.closedTransports.isEmpty())
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(listOf("nas:445"), connector.closedTransports)
    }

    @Test
    fun `播放读取租约自取用开始登记，存活确认在途时浏览操作不换传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        var transportsAfterBrowse = 0
        connector.duringPing = {
            // 播放的存活确认还在途：浏览侧这时判本地传输失效，没有租约就会把这条传输换掉。
            connector.duringPing = null
            connector.listFailure = TransportException(TimeoutException("读超时"))
            runCatching { sessions.use(target) { connection -> connection.list("") } }
            transportsAfterBrowse = connector.transports.size
            connector.listFailure = null
        }

        sessions.openPlaybackRead(target).close()

        assertEquals("浏览操作不换播放正在用的传输", 1, transportsAfterBrowse)
        assertTrue("共享传输不换也不关", connector.closedTransports.isEmpty())
    }

    @Test
    fun `浏览操作不拿播放正在读的会话做存活确认，也就不会把它作废`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        sessions.probe(target)
        val playback = sessions.openPlaybackRead(target)
        val pingsBeforeBrowse = connector.pings
        connector.pingFailure = TransportException(TimeoutException("读超时"))

        val listed = sessions.use(target) { connection -> connection.list("") }

        assertTrue("浏览侧的请求照常完成", listed.isEmpty())
        assertEquals("不拿播放正在读的会话做存活确认", pingsBeforeBrowse, connector.pings)
        assertEquals("浏览侧新建自己的会话", 2, connector.shares.size)
        assertTrue("共享传输不换也不关", connector.closedTransports.isEmpty())
        playback.close()
        assertTrue("播放的会话没被浏览侧作废", connector.closedShares.isEmpty())
    }

    @Test
    fun `传输引用归零后进入闲置宽限，宽限内重新取用不停留在途握手`() = runTest {
        val sessions = SmbSessions(connector, scope = this, idleMillis = 1_000)
        sessions.probe(target)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals("会话闲置回收", listOf("media"), connector.closedShares)
        assertTrue("传输引用归零后不立即断开", connector.closedTransports.isEmpty())

        val handshake = CompletableDeferred<Unit>()
        connector.duringConnectShare = { handshake.await() }
        val take = launch { sessions.probe(target) }
        runCurrent()
        assertTrue("在途握手期间不断开", connector.closedTransports.isEmpty())
        handshake.complete(Unit)
        runCurrent()

        assertEquals("宽限内复用同一条传输，不重开 TCP", 1, connector.transports.size)
        assertTrue("宽限内不断开", connector.closedTransports.isEmpty())
        take.join()
    }

    @Test
    fun `传输闲置宽限到点且没有在用时断开`() = runTest {
        val sessions = SmbSessions(connector, scope = this, idleMillis = 1_000)
        sessions.probe(target)
        advanceTimeBy(1_001)
        runCurrent()
        assertTrue("宽限内不断开", connector.closedTransports.isEmpty())

        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(listOf("nas:445"), connector.closedTransports)
    }

    @Test
    fun `播放读打开遇会话级状态码不记换传输分类，共享传输留着`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val sessions = SmbSessions(connector)
        connector.openReadFailure = MediaSourceException(
            MediaFailure.Unknown,
            "打不开共享内文件：电影.mkv",
            apiException(NtStatus.STATUS_NETWORK_SESSION_EXPIRED),
        )

        runCatching { sessions.openPlaybackRead(target) }

        assertTrue(
            "会话失效不等于换传输",
            sessions.playbackFailure(target.url) != SmbPlaybackFailure.Transport,
        )
        assertTrue("共享传输没被作废", connector.closedTransports.isEmpty())
    }

    @Test
    fun `播放读遇读超时不作废共享传输`() = runTest {
        connector.addFile("media", "电影.mkv", payload)
        val diagnostics = RecordingDiagnostics()
        val sessions = SmbSessions(connector, diagnostics)
        val source = sessions.openPlaybackRead(target)
        connector.readFailure = TransportException(TimeoutException("读超时"))

        runCatching { source.readAt(0, ByteArray(16), 0, 16) }

        assertTrue("不出现传输作废", diagnostics.messages.none { "传输作废" in it })
    }

    private fun apiException(status: NtStatus): SMBApiException =
        SMBApiException(status.value, SMB2MessageCommandCode.SMB2_CREATE, null)

    /** 记下诊断日志的出口：重建路径按日志内容断言。 */
    private class RecordingDiagnostics : DiagnosticsLog {
        override val enabled: Boolean = true

        val messages = mutableListOf<String>()

        override fun log(message: String) {
            messages += message
        }
    }
}
