package com.cc3301.ccplayer.network

import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaSourceException
import com.cc3301.ccplayer.streaming.ByteSource
import com.cc3301.ccplayer.streaming.LoopbackStreamServer
import com.cc3301.ccplayer.streaming.RecordingByteSource
import com.cc3301.ccplayer.streaming.httpRequest
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记录试连与打开的协议实现：模块测试只看动作落在哪个协议、句柄最后有没有关。 */
private class RecordingSource : NetworkSource {

    val probed = mutableListOf<String>()

    /** 每次打开产生一条新句柄，按发生顺序。 */
    val opened = mutableListOf<RecordingByteSource>()

    var preparedDiscards = 0

    override fun prepare(location: String): PreparedSource = object : PreparedSource {
        override suspend fun probe(location: String) {
            probed += location
        }

        override fun discard() {
            preparedDiscards++
        }
    }

    override fun open(location: String): ByteSource = RecordingByteSource(payload).also { opened += it }

    private companion object {
        val payload = ByteArray(64) { (it % 241).toByte() }
    }
}

/** 一次准备加一次试连：测试只关心分派时用。 */
private suspend fun NetworkStreams.probeForTest(location: String) {
    prepare(location).probe(location)
}

class LoopbackNetworkStreamsTest {

    private val smbServer = LoopbackStreamServer()
    private val webDavServer = LoopbackStreamServer()
    private val smb = RecordingSource()
    private val webDav = RecordingSource()
    private val streams = LoopbackNetworkStreams(
        mapOf(
            "smb" to ProtocolStreams(smb, smbServer),
            "http" to ProtocolStreams(webDav, webDavServer),
            "https" to ProtocolStreams(webDav, webDavServer),
        ),
    )

    private val smbMovie = "smb://nas/media/电影.mkv"
    private val smbSecond = "smb://nas/media/第二部.mkv"
    private val davMovie = "https://dav.example.com/dav/电影.mkv"

    @After
    fun tearDown() {
        streams.close()
    }

    /** 走一次播放请求，让回环条目建出字节源。 */
    private fun openSource(source: RecordingSource, location: String): RecordingByteSource {
        httpRequest(streams.urlFor(location))
        return source.opened.last()
    }

    @Test
    fun `试连按方案分派`() = runTest {
        streams.probeForTest(smbMovie)
        streams.probeForTest(davMovie)

        assertEquals(listOf(smbMovie), smb.probed)
        assertEquals(listOf(davMovie), webDav.probed)
    }

    @Test
    fun `本机地址按方案分派`() {
        assertTrue(streams.urlFor(smbMovie).startsWith("http://127.0.0.1:" + smbServer.port + "/"))
        assertTrue(streams.urlFor(davMovie).startsWith("http://127.0.0.1:" + webDavServer.port + "/"))
    }

    @Test
    fun `方案大小写不影响分派`() {
        val upper = "SMB://nas/media/电影.mkv"

        assertTrue(streams.urlFor(upper).startsWith("http://127.0.0.1:" + smbServer.port + "/"))
    }

    @Test
    fun `未知方案试连给出找不到原因`() = runTest {
        val exception = runCatching { streams.probeForTest("ftp://nas/media/电影.mkv") }.exceptionOrNull()

        assertEquals(MediaFailure.NotFound, (exception as MediaSourceException).failure)
    }

    @Test
    fun `未知方案取本机地址给出找不到原因`() {
        val exception = runCatching { streams.urlFor("ftp://nas/media/电影.mkv") }.exceptionOrNull()

        assertEquals(MediaFailure.NotFound, (exception as MediaSourceException).failure)
    }

    @Test
    fun `保留集合只归还被移出的位置`() {
        val kept = openSource(smb, smbMovie)
        val removed = openSource(smb, smbSecond)

        streams.retain(setOf(smbMovie, smbSecond))
        streams.retain(setOf(smbMovie))

        awaitClosed(removed)
        assertFalse("留在集合里的句柄不动", kept.closed)
    }

    @Test
    fun `保留集合未变化时不动作`() {
        streams.retain(emptySet())
        val kept = openSource(smb, smbMovie)

        streams.retain(emptySet())

        assertFalse("集合未变化时不重新派发", kept.closed)
    }

    @Test
    fun `保留集合按方案分派`() {
        val smbKept = openSource(smb, smbMovie)
        val davRemoved = openSource(webDav, davMovie)

        streams.retain(setOf(smbMovie, davMovie))
        streams.retain(setOf(smbMovie))

        awaitClosed(davRemoved)
        assertFalse("另一个协议的句柄不动", smbKept.closed)
    }

    @Test
    fun `试连的凭证按方案分派`() {
        val prepared = streams.prepare(smbMovie)
        prepared.discard()

        assertEquals("凭证只释放自己那条", 1, smb.preparedDiscards)
        assertEquals(0, webDav.preparedDiscards)
    }

    @Test
    fun `关闭时同一协议名下的句柄各关一次`() {
        val first = openSource(webDav, davMovie)
        val second = openSource(webDav, "http://dav.example.com/dav/第二部.mkv")

        streams.close()

        assertTrue("两个方案共用一个回环服务端，句柄都要关", first.closed && second.closed)
    }

    /** 关源在关源线程上做：等到句柄真的关上再断言。 */
    private fun awaitClosed(source: RecordingByteSource, timeoutMillis: Long = 2_000) {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000
        while (System.nanoTime() < deadline) {
            if (source.closed) return
            Thread.sleep(10)
        }
        assertTrue("句柄没有关闭", source.closed)
    }
}
