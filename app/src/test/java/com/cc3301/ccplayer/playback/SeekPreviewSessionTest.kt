package com.cc3301.ccplayer.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拖动预览与落定 module：interface 上的用户意图与引擎事实直接驱动，不经过 PlaybackController。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeekPreviewSessionTest {

    private class Harness(testScope: TestScope) {
        var active = true
        var loadPhase = LoadPhase.None
        var state = PlaybackState.Playing
        var paused = false
        var mediaLoaded = true
        var positionMillis = 60_000L
        var durationMillis = 600_000L

        val previewSeeks = mutableListOf<Long>()
        val previewSeekIds = mutableListOf<Long>()
        val seeks = mutableListOf<Long>()
        val seekIds = mutableListOf<Long>()
        val muteChanges = mutableListOf<Boolean>()
        val landedPositions = mutableListOf<Long>()
        val loadStartPositions = mutableListOf<Long>()
        var beforeLandingCount = 0
        var resumeCount = 0
        private var nextSeekId = 41L

        private fun newSeekId(): Long {
            nextSeekId++
            return nextSeekId
        }

        lateinit var session: SeekPreviewSession

        init {
            session = SeekPreviewSession(
                scope = CoroutineScope(UnconfinedTestDispatcher(testScope.testScheduler)),
                issuePreviewSeek = { target ->
                    previewSeeks += target
                    newSeekId().also { previewSeekIds += it }
                },
                issueSeek = { target ->
                    seeks += target
                    newSeekId().also { seekIds += it }
                },
                resumeAfterPauseEcho = {
                    if (active && loadPhase == LoadPhase.None && !paused) resumeCount++
                },
                onPreviewMuteChanged = { muteChanges += session.previewMuted },
                onBeforeLanding = { beforeLandingCount++ },
                onLoadStartPosition = { loadStartPositions += it },
                onProgressLanded = {
                    landedPositions += it
                    positionMillis = it
                },
            )
        }
    }

    @Test
    fun `预览目标取手指位置，下发目标夹在片尾余量之外`() = runTest {
        val h = Harness(this)

        h.session.updatePreview(positionMillis = 59_500, requestSeek = true, durationMillis = 60_000)

        assertEquals(59_500L, h.session.seekPreviewMillis.value)
        assertEquals(listOf(58_000L), h.previewSeeks)
        assertTrue(h.session.previewMuted)
        assertEquals(listOf(true), h.muteChanges)
    }

    @Test
    fun `不下发 seek 的预览只写显示目标，负位置夹到零`() = runTest {
        val h = Harness(this)

        h.session.updatePreview(positionMillis = 70_000, requestSeek = false, durationMillis = 600_000)
        assertTrue(h.previewSeeks.isEmpty())
        assertFalse(h.session.previewMuted)
        assertEquals(70_000L, h.session.seekPreviewMillis.value)

        h.session.updatePreview(positionMillis = -5, requestSeek = true, durationMillis = 600_000)
        assertEquals(0L, h.session.seekPreviewMillis.value)
        assertEquals(listOf(0L), h.previewSeeks)
    }

    @Test
    fun `心跳续命，心跳停止后按兜底窗口收尾`() = runTest {
        val h = Harness(this)
        h.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)

        advanceTimeBy(SeekPreviewSession.PREVIEW_IDLE_TIMEOUT_MILLIS - 1)
        assertEquals(70_000L, h.session.seekPreviewMillis.value)
        h.session.heartbeat()
        advanceTimeBy(SeekPreviewSession.PREVIEW_IDLE_TIMEOUT_MILLIS - 1)
        assertEquals(70_000L, h.session.seekPreviewMillis.value)

        advanceTimeBy(2)
        assertNull(h.session.seekPreviewMillis.value)
        assertFalse(h.session.previewMuted)
        assertNull(h.session.seekSettlement.value)
        assertEquals(listOf(true, false), h.muteChanges)
    }

    @Test
    fun `松手落点取最后一次已下发目标，不补发，声音当场恢复`() = runTest {
        val h = Harness(this)
        h.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)
        h.session.updatePreview(120_000, requestSeek = true, durationMillis = 600_000)

        h.session.commitPreview(landingAllowed = true)

        assertNull(h.session.seekPreviewMillis.value)
        assertFalse(h.session.previewMuted)
        assertEquals(listOf(true, false), h.muteChanges)
        assertTrue(h.seeks.isEmpty())
        assertEquals(1, h.beforeLandingCount)
        assertEquals(listOf(120_000L), h.landedPositions)
        assertTrue(h.session.isPositionSuppressed)
        assertTrue(h.session.isPreviewLandingInFlight)

        val stale = h.previewSeekIds.first()
        val current = h.previewSeekIds.last()
        h.session.onSeekExecuted(stale)
        assertNull(h.session.seekSettlement.value)
        h.session.onSeekExecuted(current)
        assertEquals(120_000L, h.session.seekSettlement.value?.targetMillis)
        assertFalse(h.session.isPositionSuppressed)
        assertFalse(h.session.isPreviewLandingInFlight)
    }

    @Test
    fun `预览或落定被加载期闸门挡住时只收尾，不结算`() = runTest {
        val h = Harness(this)
        h.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)

        h.session.commitPreview(landingAllowed = false)

        assertNull(h.session.seekPreviewMillis.value)
        assertFalse(h.session.previewMuted)
        assertTrue(h.landedPositions.isEmpty())
        assertFalse(h.session.isPositionSuppressed)
        h.session.onSeekExecuted(h.previewSeekIds.last())
        assertNull(h.session.seekSettlement.value)
    }

    @Test
    fun `预览与落定期间吞掉暂停回声，结算后按播放意图恢复`() = runTest {
        val h = Harness(this)
        assertFalse(h.session.onPauseEcho())

        h.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)
        assertTrue(h.session.onPauseEcho())
        h.session.commitPreview(landingAllowed = true)
        h.session.onSeekExecuted(h.previewSeekIds.last())
        assertEquals(1, h.resumeCount)

        val paused = Harness(this)
        paused.paused = true
        paused.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)
        assertTrue(paused.session.onPauseEcho())
        paused.session.commitPreview(landingAllowed = true)
        paused.session.onSeekExecuted(paused.previewSeekIds.last())
        assertEquals(0, paused.resumeCount)
    }

    @Test
    fun `播放失败收尾恢复预览静音并清掉暂停回声`() = runTest {
        val h = Harness(this)
        h.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)
        assertTrue(h.session.onPauseEcho())

        h.active = false
        h.paused = true
        h.session.onPlaybackFailed()

        assertFalse(h.session.previewMuted)
        assertEquals(listOf(true, false), h.muteChanges)
        assertEquals(0, h.resumeCount)

        // 回声标志已清：即使又回到可恢复状态，再次收尾也不会补恢复。
        h.active = true
        h.paused = false
        h.session.onPlaybackFailed()
        assertEquals(0, h.resumeCount)
    }

    @Test
    fun `外部跳转落定不算预览落定，暂停回声不吞`() = runTest {
        val h = Harness(this)
        h.session.seekTo(45_000, loading = false)

        assertFalse(h.session.isPreviewLandingInFlight)
        assertTrue(h.session.isPositionSuppressed)
        assertFalse(h.session.onPauseEcho())
        h.session.onSeekExecuted(h.seekIds.last())
        assertFalse(h.session.isPositionSuppressed)
    }

    @Test
    fun `取消与新加载清掉预览、静音与落定，旧回执不再结算`() = runTest {
        val cancelled = Harness(this)
        cancelled.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)
        val cancelledId = cancelled.previewSeekIds.last()
        cancelled.session.cancelPreview()
        assertNull(cancelled.session.seekPreviewMillis.value)
        assertFalse(cancelled.session.previewMuted)
        assertFalse(cancelled.session.isPositionSuppressed)
        cancelled.session.onSeekExecuted(cancelledId)
        assertNull(cancelled.session.seekSettlement.value)

        val reset = Harness(this)
        reset.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)
        reset.session.commitPreview(landingAllowed = true)
        val resetId = reset.previewSeekIds.last()
        reset.session.resetForNewLoad()
        assertFalse(reset.session.isPositionSuppressed)
        assertFalse(reset.session.previewMuted)
        reset.session.onSeekExecuted(resetId)
        assertNull(reset.session.seekSettlement.value)
    }

    @Test
    fun `滚轮每格当场收尾，基数按最后一次已下发目标累加`() = runTest {
        val h = Harness(this)

        assertEquals(70_000L, h.session.wheelStep(10_000, 60_000, 600_000))
        assertNull(h.session.seekPreviewMillis.value)
        assertFalse(h.session.previewMuted)
        assertEquals(listOf(70_000L), h.previewSeeks)
        assertTrue(h.seeks.isEmpty())

        assertEquals(80_000L, h.session.wheelStep(10_000, 60_000, 600_000))
        assertEquals(listOf(70_000L, 80_000L), h.previewSeeks)
        assertNull(h.session.seekSettlement.value)
    }

    @Test
    fun `播放位置追上滚轮落点后，下一格从播放位置起算`() = runTest {
        val h = Harness(this)
        assertEquals(70_000L, h.session.wheelStep(10_000, 60_000, 600_000))

        h.positionMillis = 70_200L
        h.session.onPositionChanged(70_200L)

        assertEquals(80_200L, h.session.wheelStep(10_000, 70_200, 600_000))
    }

    @Test
    fun `滚轮在起点或时长未知时不动作`() = runTest {
        val h = Harness(this)
        h.positionMillis = 0L
        assertNull(h.session.wheelStep(-10_000, 0, 600_000))
        assertNull(h.session.wheelStep(10_000, 60_000, 0))
        assertTrue(h.previewSeeks.isEmpty())
        assertTrue(h.landedPositions.isEmpty())
        assertTrue(h.muteChanges.isEmpty())
    }

    @Test
    fun `外部跳转下发普通 seek，与已下发预览同目标时复用那一跳`() = runTest {
        val same = Harness(this)
        same.session.updatePreview(120_000, requestSeek = true, durationMillis = 600_000)
        val previewId = same.previewSeekIds.last()
        same.session.seekTo(120_000, loading = false)
        assertTrue(same.seeks.isEmpty())
        assertTrue(same.loadStartPositions.isEmpty())
        same.session.onSeekExecuted(previewId)
        assertEquals(120_000L, same.session.seekSettlement.value?.targetMillis)

        val different = Harness(this)
        different.session.updatePreview(120_000, requestSeek = true, durationMillis = 600_000)
        different.session.seekTo(45_000, loading = true)
        assertEquals(listOf(45_000L), different.seeks)
        assertEquals(listOf(45_000L), different.loadStartPositions)
        assertEquals(1, different.beforeLandingCount)
        different.session.onSeekExecuted(different.previewSeekIds.last())
        assertNull(different.session.seekSettlement.value)
        different.session.onSeekExecuted(different.seekIds.last())
        assertEquals(45_000L, different.session.seekSettlement.value?.targetMillis)
    }

    @Test
    fun `落定通知的 id 跨 module 实例继续递增`() = runTest {
        val first = settleOnce(this)
        val second = settleOnce(this)
        assertTrue(second.id > first.id)
    }

    private fun settleOnce(testScope: TestScope): SeekSettlement {
        val h = Harness(testScope)
        h.session.updatePreview(70_000, requestSeek = true, durationMillis = 600_000)
        h.session.commitPreview(landingAllowed = true)
        h.session.onSeekExecuted(h.previewSeekIds.last())
        return h.session.seekSettlement.value ?: error("落定没有通知")
    }
}
