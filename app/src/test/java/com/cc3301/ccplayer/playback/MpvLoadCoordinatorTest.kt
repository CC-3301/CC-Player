package com.cc3301.ccplayer.playback

import `is`.xyz.mpv.MPVLib
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎事件到“替换 / 失败”的映射，以及 eof-reached 作为唯一自然播完信号。
 */
class MpvLoadCoordinatorTest {

    @Test
    fun `a clean session reports the natural end once at eof`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))

        assertNotNull(coordinator.onEofChanged(true))
        assertNull(coordinator.onEofChanged(true))
    }

    @Test
    fun `a file that ends before eof is a failure`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))

        assertEquals(MpvLoadCoordinator.End.Failed, coordinator.onEndFile().end)
    }

    @Test
    fun `a seek after eof allows the next natural end to report again`() {
        val coordinator = MpvLoadCoordinator()
        val spec = coordinator.start("root/ep1.mkv")
        assertEquals(spec, coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(spec.token, coordinator.onEofChanged(true))
        assertEquals(null, coordinator.onEofChanged(true))

        // 拖回片尾外再播到结尾：同一代际要能再次上报播完。
        coordinator.onSeekStarted()
        assertEquals(spec.token, coordinator.onEofChanged(true))
    }

    @Test
    fun `an end after the reported eof settles the loaded file`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.onEofChanged(true)

        assertEquals(MpvLoadCoordinator.End.Ended, coordinator.onEndFile().end)
        assertFalse(coordinator.isFileLoaded)
    }

    @Test
    fun `an eof reset before an unload still settles as the natural end`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.onEofChanged(true)
        // 卸载时属性可能先回到 false，但播完已经上报过。
        coordinator.onEofChanged(false)

        assertEquals(MpvLoadCoordinator.End.Ended, coordinator.onEndFile().end)
    }

    @Test
    fun `the old file end caused by a replacement is not an end of playback`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.start("root/ep1.mkv")

        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertNotNull(coordinator.onEofChanged(true))
    }

    @Test
    fun `a load that fails before FILE_LOADED is a failure`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.start("root/ep2.mkv")

        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(MpvLoadCoordinator.End.Failed, coordinator.onEndFile().end)
    }

    @Test
    fun `a stale FILE_LOADED for another file is ignored`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.start("root/ep2.mkv")

        assertNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertFalse(coordinator.isFileLoaded)
    }

    @Test
    fun `eof updates from an older generation are ignored`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.start("root/ep2.mkv")
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertNull(coordinator.onEofChanged(true))

        assertEquals(MpvLoadCoordinator.End.Failed, coordinator.onEndFile().end)
    }

    @Test
    fun `eof after an explicit stop is ignored`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.stop()

        assertNull(coordinator.onEofChanged(true))
    }

    @Test
    fun `cancelling while the target is still loading swallows the aborted target end`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))

        // 切集开始：旧文件会被替换。
        coordinator.start("root/ep2.mkv")
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        // 目标还在加载时取消：恢复原视频的 loadfile 取代了在途目标。
        coordinator.start("root/ep1.mkv")
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        // 被中止的目标之后，恢复文件正常打开并自然播完。
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertNotNull(coordinator.onEofChanged(true))
        assertEquals(MpvLoadCoordinator.End.Ended, coordinator.onEndFile().end)
    }

    @Test
    fun `an old end arriving late is swallowed by the pending counter`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))

        coordinator.start("root/ep2.mkv")
        // 恢复命令先到，旧文件与在途目标的结束事件都还没到。
        coordinator.start("root/ep3.mkv")

        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertNotNull(coordinator.onFileLoaded("root/ep3.mkv"))
        assertNotNull(coordinator.onEofChanged(true))
    }

    @Test
    fun `a stop end is swallowed and the next file loads cleanly`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.stop()

        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertNotNull(coordinator.onEofChanged(true))
    }

    @Test
    fun `a stop during an in-flight replacement swallows both pending ends`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))

        // 切集：旧文件被替换，目标仍在途。
        coordinator.start("root/ep2.mkv")
        // 在途目标未结束时停止，然后立即重开原视频。
        coordinator.stop()
        coordinator.start("root/ep1.mkv")

        // 旧文件与在途目标各产生一次 END_FILE，都不能当成失败。
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertNotNull(coordinator.onEofChanged(true))
    }

    @Test
    fun `a FILE_LOADED arriving after stop is ignored`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        coordinator.stop()

        assertNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertFalse(coordinator.isFileLoaded)
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)

        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `concurrent start and event calls stay consistent`() {
        val coordinator = MpvLoadCoordinator()
        val pool = Executors.newFixedThreadPool(4)
        repeat(500) {
            pool.execute { coordinator.start("root/ep1.mkv") }
            pool.execute { coordinator.onFileLoaded("root/ep1.mkv") }
            pool.execute { coordinator.onEofChanged(true) }
            pool.execute { coordinator.onEndFile() }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))

        coordinator.reset()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertNotNull(coordinator.onEofChanged(true))
        assertEquals(MpvLoadCoordinator.End.Ended, coordinator.onEndFile().end)
    }

    @Test
    fun `a ready processed before the seek event keeps the old serial`() {
        val coordinator = loadedCoordinator()
        assertEquals(0, coordinator.acceptReady(needsFrameConfirmation = true)?.serial)

        // seek 命令已下发，但旧的 PLAYBACK_RESTART 先于 MPV_EVENT_SEEK 被处理。
        val seekSerial = coordinator.reserveSeekSerial()
        assertEquals(1, seekSerial)
        coordinator.onSeekIssued(seekSerial)
        assertEquals(0, coordinator.acceptReady(needsFrameConfirmation = false)?.serial)

        // SEEK 事件到达后，后续 ready 才使用新序号。
        coordinator.onSeekEvent()
        assertEquals(1, coordinator.acceptReady(needsFrameConfirmation = false)?.serial)
        assertEquals(1, coordinator.acceptReady(needsFrameConfirmation = true)?.serial)
    }

    @Test
    fun `each seek event advances the accepted serial in order`() {
        val coordinator = loadedCoordinator()

        val first = coordinator.reserveSeekSerial()
        val second = coordinator.reserveSeekSerial()
        assertEquals(1, first)
        assertEquals(2, second)
        coordinator.onSeekIssued(first)
        coordinator.onSeekIssued(second)

        coordinator.onSeekEvent()
        assertEquals(1, coordinator.acceptReady(needsFrameConfirmation = false)?.serial)

        coordinator.onSeekEvent()
        assertEquals(2, coordinator.acceptReady(needsFrameConfirmation = true)?.serial)
    }

    @Test
    fun `an extra seek event after a reissue does not move the accepted serial`() {
        val coordinator = loadedCoordinator()

        val replaced = coordinator.reserveSeekSerial()
        val reissued = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(replaced)
        coordinator.onSeekReissued(replaced, reissued)

        // 被替换的那条命令也来了一条 SEEK 事件：消费指针停在新序号，不再被推走。
        coordinator.onSeekEvent()
        coordinator.onSeekEvent()
        assertEquals(reissued, coordinator.acceptReady(needsFrameConfirmation = false)?.serial)
    }

    @Test
    fun `a repeated ready in the same seek serial is reported once`() {
        val coordinator = loadedCoordinator()

        assertEquals(0, coordinator.acceptReady(needsFrameConfirmation = true)?.serial)
        assertEquals(null, coordinator.acceptReady(needsFrameConfirmation = true))
        assertEquals(0, coordinator.acceptReady(needsFrameConfirmation = false)?.serial)
        assertEquals(null, coordinator.acceptReady(needsFrameConfirmation = false))
    }

    @Test
    fun `a refresh serial is consumed by its own seek event`() {
        val coordinator = loadedCoordinator()
        val refresh = coordinator.beginRefreshSeek()

        val event = coordinator.onSeekEvent()
        assertEquals(refresh, event?.serial)
        assertTrue(event?.refresh == true)
        assertEquals(refresh, coordinator.acceptedSeekSerial())
    }

    @Test
    fun `refresh and real seek serials are consumed in command order`() {
        val coordinator = loadedCoordinator()
        val refresh = coordinator.beginRefreshSeek()
        val real = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(real)

        // 刷新自己的 SEEK 只归刷新；真实 seek 的 SEEK 照常推进 accepted 序号。
        val refreshEvent = coordinator.onSeekEvent()
        assertTrue(refreshEvent?.refresh == true)
        assertEquals(refresh, refreshEvent?.serial)
        val realEvent = coordinator.onSeekEvent()
        assertFalse(realEvent?.refresh == true)
        assertEquals(real, realEvent?.serial)
        assertEquals(real, coordinator.acceptedSeekSerial())
    }

    @Test
    fun `a timeout tombstone consumes a late seek without moving accepted`() {
        var now = 0L
        val coordinator = loadedCoordinator(nowMillis = { now })
        val refresh = coordinator.beginRefreshSeek()
        now = REFRESH_SEEK_TIMEOUT_MILLIS
        assertEquals(refresh, coordinator.onRefreshTimeout(refresh))
        val real = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(real)

        // 迟到的刷新 SEEK 只消费坟标，不改 ready 的 accepted 序号。
        val late = coordinator.onSeekEvent()
        assertTrue(late?.tombstone == true)
        assertEquals(0, coordinator.acceptedSeekSerial())

        assertEquals(real, coordinator.onSeekEvent()?.serial)
        assertEquals(real, coordinator.acceptedSeekSerial())
    }

    @Test
    fun `cancelling a refresh keeps its serial as a tombstone`() {
        var now = 0L
        val coordinator = loadedCoordinator(nowMillis = { now })
        val refresh = coordinator.beginRefreshSeek()

        // 翻转/分离：序号不能直接丢，否则迟到的 SEEK 会吃掉下一条真实序号。
        now = REFRESH_SEEK_TIMEOUT_MILLIS
        assertEquals(refresh, coordinator.cancelRefreshSeek())
        val real = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(real)

        val late = coordinator.onSeekEvent()
        assertTrue(late?.tombstone == true)
        assertEquals(0, coordinator.acceptedSeekSerial())

        val realEvent = coordinator.onSeekEvent()
        assertEquals(real, realEvent?.serial)
        assertEquals(real, coordinator.acceptedSeekSerial())
    }

    @Test
    fun `a cancelled refresh no longer claims its receipt`() {
        val coordinator = loadedCoordinator()
        coordinator.beginRefreshSeek()
        coordinator.cancelRefreshSeek()
        coordinator.onSeekEvent()

        assertNull(coordinator.claimRefreshReceipt())
        assertFalse(coordinator.isRefreshSeekCurrent())
    }

    @Test
    fun `an expired tombstone is recycled before the next refresh reservation`() {
        var now = 0L
        val coordinator = loadedCoordinator(nowMillis = { now })
        val stale = coordinator.beginRefreshSeek()
        now = REFRESH_SEEK_TIMEOUT_MILLIS
        assertEquals(stale, coordinator.onRefreshTimeout(stale))

        // 登记后超过 3 秒仍没有迟到事件：下一次预留回收坟标，新刷新才能认回自己的回执。
        now = REFRESH_SEEK_TIMEOUT_MILLIS * 2 + 1
        val refresh = coordinator.beginRefreshSeek()
        val event = coordinator.onSeekEvent()
        assertEquals(refresh, event?.serial)
        assertTrue(event?.refresh == true)
        assertEquals(refresh, coordinator.claimRefreshReceipt())
    }

    @Test
    fun `a tombstone is not recycled within three seconds of registration`() {
        var now = 0L
        val coordinator = loadedCoordinator(nowMillis = { now })
        val stale = coordinator.beginRefreshSeek()
        now = REFRESH_SEEK_TIMEOUT_MILLIS
        assertEquals(stale, coordinator.onRefreshTimeout(stale))

        // 登记后 1 秒：迟到事件仍可能来消费坟标，后续真实 seek 的序号不被顶替。
        now = REFRESH_SEEK_TIMEOUT_MILLIS + 1_000
        val real = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(real)

        val late = coordinator.onSeekEvent()
        assertTrue(late?.tombstone == true)
        assertEquals(0, coordinator.acceptedSeekSerial())

        val realEvent = coordinator.onSeekEvent()
        assertEquals(real, realEvent?.serial)
        assertEquals(real, coordinator.acceptedSeekSerial())
    }

    @Test
    fun `a recycled tombstone does not take over the next real seek`() {
        var now = 0L
        val coordinator = loadedCoordinator(nowMillis = { now })
        val stale = coordinator.beginRefreshSeek()
        now = REFRESH_SEEK_TIMEOUT_MILLIS
        assertEquals(stale, coordinator.onRefreshTimeout(stale))

        // 登记后超过 3 秒：坟标被回收，后续真实 seek 的 SEEK 不会被它提前吃掉。
        now = REFRESH_SEEK_TIMEOUT_MILLIS * 2 + 1
        val real = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(real)

        val event = coordinator.onSeekEvent()
        assertFalse(event?.tombstone == true)
        assertEquals(real, event?.serial)
        assertEquals(real, coordinator.acceptedSeekSerial())
    }

    @Test
    fun `discarding an unseen refresh serial keeps later seeks aligned`() {
        val coordinator = loadedCoordinator()
        val refresh = coordinator.beginRefreshSeek()
        // 命令下发失败或新加载：确定不会再有事件，直接撤掉预留序号。
        coordinator.discardRefreshSeek()

        val real = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(real)
        assertEquals(real, coordinator.onSeekEvent()?.serial)
        assertEquals(real, coordinator.acceptedSeekSerial())
    }

    private fun loadedCoordinator(nowMillis: () -> Long = { 0L }): MpvLoadCoordinator =
        MpvLoadCoordinator(nowMillis = nowMillis).apply {
            start("root/ep1.mkv")
            onFileLoaded("root/ep1.mkv")
        }

    @Test
    fun `a new load clears pending seeks and the accepted serial`() {
        val coordinator = loadedCoordinator()
        coordinator.onSeekIssued(coordinator.reserveSeekSerial())

        // 上一轮 seek 没等到 MPV_EVENT_SEEK 就开始了新加载。
        coordinator.start("root/ep1.mkv")
        coordinator.onEndFile()
        coordinator.onFileLoaded("root/ep1.mkv")
        assertEquals(0, coordinator.acceptReady(needsFrameConfirmation = false)?.serial)

        val serial = coordinator.reserveSeekSerial()
        assertEquals(1, serial)
        coordinator.onSeekIssued(serial)
        coordinator.onSeekEvent()
        assertEquals(1, coordinator.acceptReady(needsFrameConfirmation = true)?.serial)
    }

    @Test
    fun `reset clears the replacement and end state`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertNotNull(coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.start("root/ep2.mkv")
        coordinator.reset()

        assertFalse(coordinator.isFileLoaded)
        assertEquals(MpvLoadCoordinator.End.Failed, coordinator.onEndFile().end)
    }

    @Test
    fun `FILE_LOADED is associated with the start that produced it`() {
        val coordinator = MpvLoadCoordinator()
        val first = coordinator.start("root/ep1.mkv")
        assertEquals(first, coordinator.onFileLoaded("root/ep1.mkv"))

        val second = coordinator.start("root/ep1.mkv")

        // 同 URL 重载：旧文件的结束事件没消化前，迟到的 FILE_LOADED 不能被认成新代际。
        assertNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(first, coordinator.onEndFile().spec)
        assertEquals(second, coordinator.onFileLoaded("root/ep1.mkv"))

        // 事件按命令顺序对应：第三个 start 之后同样先来旧文件的结束。
        val third = coordinator.start("root/ep1.mkv")
        assertNull(coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(second, coordinator.onEndFile().spec)
        assertEquals(third, coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `a superseded in-flight load is skipped on its end event`() {
        val coordinator = MpvLoadCoordinator()
        val first = coordinator.start("root/ep1.mkv")
        val second = coordinator.start("root/ep2.mkv")

        assertEquals(first, coordinator.onEndFile().spec)
        assertEquals(second, coordinator.onFileLoaded("root/ep2.mkv"))
    }

    @Test
    fun `a same URL reload keeps the old event on the old generation`() {
        val coordinator = MpvLoadCoordinator()
        val old = coordinator.start("root/ep1.mkv")
        assertEquals(old, coordinator.onFileLoaded("root/ep1.mkv"))

        val replacement = coordinator.start("root/ep1.mkv")
        assertEquals(old, coordinator.onEndFile().spec)
        assertEquals(replacement, coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `the end queue matches repeated replacements in command order`() {
        val coordinator = MpvLoadCoordinator()
        val first = coordinator.start("root/ep1.mkv")
        assertEquals(first, coordinator.onFileLoaded("root/ep1.mkv"))

        val second = coordinator.start("root/ep2.mkv")
        val third = coordinator.start("root/ep3.mkv")

        assertEquals(first, coordinator.onEndFile().spec)
        assertEquals(second, coordinator.onEndFile().spec)
        assertEquals(third, coordinator.onFileLoaded("root/ep3.mkv"))
    }

    @Test
    fun `a late FILE_LOADED from a natural end does not attach to the next load`() {
        val coordinator = MpvLoadCoordinator()
        val first = coordinator.start("root/ep1.mkv")
        assertEquals(first, coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(first, coordinator.onEndFile().spec)

        val second = coordinator.start("root/ep1.mkv")
        assertEquals(second, coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `stop drops in-flight loads and the stopped file's end`() {
        val coordinator = MpvLoadCoordinator()
        val first = coordinator.start("root/ep1.mkv")
        assertEquals(first, coordinator.onFileLoaded("root/ep1.mkv"))
        val inFlight = coordinator.start("root/ep2.mkv")
        coordinator.stop()

        // 被替换的旧文件与被停止的在途加载各来一次 END_FILE。
        assertEquals(first, coordinator.onEndFile().spec)
        assertEquals(inFlight, coordinator.onEndFile().spec)
        assertEquals(null, coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `FILE_LOADED without a path claims no in-flight load`() {
        val coordinator = MpvLoadCoordinator()
        val spec = coordinator.start("root/ep1.mkv")

        // mpv 还没给出 path：没有可核对的归属，不认领这次加载。
        assertNull(coordinator.onFileLoaded(null))

        // 队首没被消耗：归属对上的一次照常认领。
        assertEquals(spec, coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `a late FILE_LOADED after stop does not take the new load's place`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        coordinator.stop()
        val restarted = coordinator.start("root/ep2.mkv")

        // 停止前旧文件的迟到 FILE_LOADED：路径不属于新队首，不能出队。
        assertEquals(
            null,
            coordinator.onFileLoaded("root/ep1.mkv"),
        )
        assertEquals(restarted, coordinator.onFileLoaded("root/ep2.mkv"))
    }

    @Test
    fun `a stale ready from an old generation does not take the current slot`() {
        val coordinator = MpvLoadCoordinator()
        val first = coordinator.start("root/ep1.mkv")
        assertEquals(first, coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.start("root/ep2.mkv")
        val current = coordinator.start("root/ep3.mkv")
        // 被取代目标的迟到 FILE_LOADED 落到旧代际：不接管当前代际。
        assertNull(coordinator.onFileLoaded("root/ep2.mkv"))

        // 旧代际 ready 先到：既不上报，也不占当前代际的去重槽。
        assertEquals(null, coordinator.acceptReady(needsFrameConfirmation = true))

        assertEquals(current, coordinator.onFileLoaded("root/ep3.mkv"))
        val ready = coordinator.acceptReady(needsFrameConfirmation = true)
        assertEquals(current, ready?.spec)
        assertEquals(0, ready?.serial)
    }

    @Test
    fun `a reissued seek replaces its registration so a single seek event still lands`() {
        val coordinator = MpvLoadCoordinator()
        val spec = coordinator.start("root/ep1.mkv")
        assertEquals(spec, coordinator.onFileLoaded("root/ep1.mkv"))

        val replaced = coordinator.reserveSeekSerial()
        val reissued = coordinator.reserveSeekSerial()
        coordinator.onSeekIssued(replaced)
        // 改写后的再次下发：被替换的那条命令可能不再产生 SEEK 事件。
        coordinator.onSeekReissued(replaced, reissued)

        // 只来一条 SEEK 事件：序号推进到新的一跳，落定对得上，不用等超时。
        coordinator.onSeekEvent()
        val ready = coordinator.acceptReady(needsFrameConfirmation = false)
        assertEquals(spec, ready?.spec)
        assertEquals(reissued, ready?.serial)
    }

    @Test
    fun `a START_FILE token is taken from the load queue head`() {
        val coordinator = MpvLoadCoordinator()

        val first = coordinator.start("root/ep1.mkv")
        assertEquals(first.token, coordinator.pendingLoadToken())

        assertEquals(first, coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(null, coordinator.pendingLoadToken())

        val second = coordinator.start("root/ep2.mkv")
        assertEquals(second.token, coordinator.pendingLoadToken())
    }

    @Test
    fun `the old END_FILE is consumed before the next START_FILE token`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        coordinator.onFileLoaded("root/ep1.mkv")
        val second = coordinator.start("root/ep2.mkv")

        // 固定事件顺序：旧文件的 END_FILE 先到并被吞掉，下一个 START_FILE 才归属新加载。
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(second.token, coordinator.pendingLoadToken())
    }

    @Test
    fun `a stopped queue exposes no START_FILE token`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        coordinator.stop()

        // stop 清空在途加载后，迟到的 START_FILE 不会拿到旧令牌。
        assertEquals(null, coordinator.pendingLoadToken())

        val next = coordinator.start("root/ep2.mkv")
        assertEquals(next.token, coordinator.pendingLoadToken())
    }

    @Test
    fun `discarding a dead generation lets the restore load own the next FILE_LOADED`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep2.mkv")
        coordinator.discardInFlight()

        val restored = coordinator.start("root/ep1.mkv")
        // 死代际迟到的 END_FILE 先到：被丢弃，不伤恢复加载；结束计数已收尾。
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(restored, coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(restored, coordinator.acceptReady(needsFrameConfirmation = false)?.spec)
        // 恢复文件自己的自然结束由 eof-reached 上报一次。
        assertEquals(restored.token, coordinator.onEofChanged(true))
    }

    @Test
    fun `an end after eof settles the loaded generation`() {
        val coordinator = MpvLoadCoordinator()
        val spec = coordinator.start("root/ep1.mkv")
        assertEquals(spec, coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(spec.token, coordinator.onEofChanged(true))

        assertEquals(MpvLoadCoordinator.End.Ended, coordinator.onEndFile().end)
        assertEquals(null, coordinator.currentLoadedToken())
        assertEquals(null, coordinator.acceptReady(needsFrameConfirmation = false))
    }

    @Test
    fun `a keep-open natural end reports eof without an END_FILE`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        assertEquals("root/ep1.mkv", coordinator.onFileLoaded("root/ep1.mkv")?.url)

        assertEquals(1, coordinator.onEofChanged(true))
        // 自然播完本身没有 END_FILE；下一次 loadfile 仍会替换旧文件并产生一次结束事件。
        val next = coordinator.start("root/ep2.mkv")
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(next, coordinator.onFileLoaded("root/ep2.mkv"))
        assertEquals(next, coordinator.acceptReady(needsFrameConfirmation = false)?.spec)
    }

    @Test
    fun `a retargeted load is accepted before the superseded target ends`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        coordinator.onFileLoaded("root/ep1.mkv")
        coordinator.start("root/ep2.mkv")
        val finalTarget = coordinator.start("root/ep3.mkv")

        // ep2 被再次切集取代，它的 END_FILE 迟到；ep3 的 FILE_LOADED 不能因此卡死。
        assertEquals(finalTarget, coordinator.onFileLoaded("root/ep3.mkv"))
        assertEquals(finalTarget, coordinator.acceptReady(needsFrameConfirmation = false)?.spec)

        // 被取代目标的 END_FILE 仍按替换吞掉，不影响已加载的最终目标。
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(finalTarget.token, coordinator.currentLoadedToken())
    }

    @Test
    fun `a late FILE_LOADED for a stopped same URL load is rejected by the end count`() {
        val coordinator = MpvLoadCoordinator()
        val first = coordinator.start("root/ep1.mkv")
        assertEquals(first, coordinator.onFileLoaded("root/ep1.mkv"))
        coordinator.stop()
        val replacement = coordinator.start("root/ep1.mkv")

        // 同 URL：path 校验无法区分，靠 stop 留下的待吞结束事件拒绝旧 FILE_LOADED。
        assertEquals(null, coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(replacement, coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `a late FILE_LOADED for a stopped in-flight same URL load is rejected`() {
        val coordinator = MpvLoadCoordinator()
        coordinator.start("root/ep1.mkv")
        coordinator.stop()
        val replacement = coordinator.start("root/ep1.mkv")

        assertEquals(null, coordinator.onFileLoaded("root/ep1.mkv"))
        assertEquals(MpvLoadCoordinator.End.Replaced, coordinator.onEndFile().end)
        assertEquals(replacement, coordinator.onFileLoaded("root/ep1.mkv"))
    }

    @Test
    fun `the first position after a start only rebuilds the baseline`() {
        val gate = PositionProgressGate()
        gate.onStart(0)

        assertFalse(gate.onPosition(0))
        assertTrue(gate.onPosition(40))
    }

    @Test
    fun `a queued old position after a backward seek is not progress`() {
        val gate = PositionProgressGate()
        gate.onStart(0)
        assertFalse(gate.onPosition(1_000))

        gate.onSeek(200)

        // 队列里较大的旧位置先到：只能重建基线，不能当作出帧证据。
        assertFalse(gate.onPosition(1_000))
        assertFalse(gate.onPosition(250))
        assertTrue(gate.onPosition(260))
    }

    @Test
    fun `a jump larger than two seconds only rebuilds the baseline`() {
        val gate = PositionProgressGate()
        gate.onStart(0)
        assertFalse(gate.onPosition(0))

        // 超过 2000ms 的跳变不能算前进，只重建基线。
        assertFalse(gate.onPosition(5_000))
        assertTrue(gate.onPosition(5_040))
    }

    @Test
    fun `mpv error logs are attributed to the load token and keep the root cause`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        bridge.logMessage("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_INFO, "普通信息")
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "打开文件失败")
        bridge.logMessage("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "  ")
        bridge.logMessage("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_WARN, "警告不算错误")
        bridge.logMessage("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "解码失败")

        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u1", 1)))
        assertEquals(listOf(1 to "cplayer: 打开文件失败 | ffmpeg: 解码失败"), failures)

        // 读取后只清理该令牌：下一次 END_FILE 不再带出同一文本。
        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u1", 1)))
        assertEquals(listOf(1 to "cplayer: 打开文件失败 | ffmpeg: 解码失败", 1 to null), failures)
    }

    @Test
    fun `mpv error logs keep the first error and the latest capacity`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        bridge.logMessage("a", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "1")
        bridge.logMessage("a", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "2")
        bridge.logMessage("a", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "3")
        bridge.logMessage("a", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "4")

        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u1", 1)))

        // 首条根因不能被后续错误挤掉。
        assertEquals(listOf(1 to "a: 1 | a: 3 | a: 4"), failures)
    }

    @Test
    fun `opening errors before START_FILE stay with their own load`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        // 打开阶段失败可能没有 START_FILE：start 之后到达的日志仍归本次加载。
        bridge.onStartLoad(1)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "打开失败")

        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u1", 1)))
        assertEquals(listOf(1 to "cplayer: 打开失败"), failures)
    }

    @Test
    fun `error capacity is per load token`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        listOf("a1", "a2", "a3", "a4").forEach {
            bridge.logMessage("a", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, it)
        }
        bridge.onStartLoad(2)
        listOf("b1", "b2", "b3", "b4").forEach {
            bridge.logMessage("b", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, it)
        }

        // 旧令牌残留不能挤掉本轮的首条根因。
        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u2", 2)))
        assertEquals(listOf(2 to "b: b1 | b: b3 | b: b4"), failures)
    }

    @Test
    fun `a null START_FILE token does not attach logs to the previous load`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "旧文件错误")
        // 队列已被 stop 清空：START_FILE 拿不到令牌，之后的日志不能再挂到旧加载。
        bridge.onStartFile(null)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "停止后日志")

        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u1", 1)))
        assertEquals(listOf(1 to "cplayer: 旧文件错误"), failures)
    }

    @Test
    fun `a late START_FILE for an older load does not move the failure anchor`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(2)
        bridge.onStartFile(2)
        bridge.onStartLoad(3)
        // 旧 START_FILE 迟到：activeToken 可以切回旧令牌，但兜底锚点必须仍是令牌 3。
        bridge.onStartFile(2)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "令牌 3 的打开失败")

        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u3", 3)))
        assertEquals(listOf(3 to "cplayer: 令牌 3 的打开失败"), failures)
    }

    @Test
    fun `a replaced END_FILE drops old unload logs mixed into the new load`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "旧文件错误")

        bridge.onStartLoad(2)
        // start 后、START_FILE 前到达的旧文件卸载日志会按新令牌入桶。
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "旧文件卸载错误")
        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Replaced, LoadSpec("u1", 1)))

        // 新加载没有 START_FILE 就失败：不能把旧卸载日志当成本轮错误文本。
        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u2", 2)))
        assertEquals(listOf(2 to null), failures)
    }

    @Test
    fun `a late log from the previous load does not enter the next load's error text`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        // 新加载已下发但本轮 START_FILE 还没到：排队日志暂时挂在本轮，随后由 START_FILE 清掉。
        bridge.onStartLoad(2)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "上一轮迟到错误")
        bridge.onStartFile(2)
        bridge.logMessage("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "本轮错误")

        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u2", 2)))
        assertEquals(listOf(2 to "ffmpeg: 本轮错误"), failures)
    }

    @Test
    fun `START_FILE only clears entries of the same token`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "旧文件错误")
        bridge.onStartLoad(2)
        bridge.onStartFile(2)
        bridge.logMessage("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "本轮旧条目")
        bridge.onStartFile(2)
        bridge.logMessage("ffmpeg", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "本轮错误")

        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Replaced, LoadSpec("u1", 1)))
        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, LoadSpec("u2", 2)))
        assertEquals(listOf(2 to "ffmpeg: 本轮错误"), failures)
    }

    @Test
    fun `an END_FILE without its load is not reported as a failure`() {
        val failures = mutableListOf<Pair<Int, String?>>()
        val bridge = MpvErrorLogBridge { token, text -> failures += token to text }

        bridge.onStartLoad(1)
        bridge.onStartFile(1)
        bridge.logMessage("cplayer", MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR, "无法归属的错误")
        bridge.onEndFile(LoadEnd(MpvLoadCoordinator.End.Failed, spec = null))

        assertTrue(failures.isEmpty())
    }
}
