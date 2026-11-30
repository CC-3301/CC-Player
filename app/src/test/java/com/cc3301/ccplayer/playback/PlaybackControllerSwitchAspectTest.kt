package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import com.cc3301.ccplayer.progress.MediaProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 切集的画面比例时间点：目标首帧上屏即换比例，换矩形时重绘一次，失败回退仍用旧比例。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerSwitchAspectTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    @Test
    fun `续播位置未查明时目标首帧上屏就换比例`() = runTest {
        val controller = playingController()
        progress.records["root/ep2.mkv"] = MediaProgress("root/ep2.mkv", 20_000, 600_000, 0)
        progress.holdFinds()
        assertEquals(1920.0 / 1080.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)

        // 续播位置还没查明：就绪要等续播 seek，但屏上已经是目标画面，比例当场换新。
        engine.reportFirstFrameReady()

        assertEquals(1080.0 / 1920.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)
        assertEquals(PlaybackState.Loading, controller.state.value)
        assertTrue(controller.switching.value)
    }

    @Test
    fun `采用早于就绪不影响续播位置与就绪判定`() = runTest {
        val controller = playingController()
        progress.records["root/ep2.mkv"] = MediaProgress("root/ep2.mkv", 20_000, 600_000, 0)
        progress.holdFinds()

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        engine.reportFirstFrameReady()
        // 采用比例不改播放位置：没有为换比例另发命令。
        assertTrue(engine.seekPositions.isEmpty())

        progress.releaseFinds()
        runCurrent()

        // 续播 seek 照常发到续播位置。
        assertEquals(20_000L, engine.seekPositions.last())
        assertTrue(controller.switching.value)

        engine.reportFirstFrameReady()

        assertFalse(controller.switching.value)
        assertEquals(PlaybackState.Playing, controller.state.value)
        assertEquals(20_000L, controller.progress.value.positionMillis)
        assertEquals(1080.0 / 1920.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `目标比例与当前矩形相同时不重绘`() = runTest {
        val controller = playingController()

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportFirstFrameReady()

        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `换矩形时同一目标只重绘一次`() = runTest {
        val controller = playingController("ep1.mkv", "ep2.mkv", "ep3.mkv")

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        val fadesBefore = engine.fadeInDurations.size

        engine.reportFirstFrameReady()

        assertEquals(1, engine.refreshFrameCalls)
        // 重绘不动播放位置与声音：没有下发 seek，也没有重新淡入。
        assertTrue(engine.seekPositions.isEmpty())
        assertEquals(fadesBefore, engine.fadeInDurations.size)

        // 同一目标再出一帧：矩形没变，不重复重绘。
        engine.reportFramePresented()
        assertEquals(1, engine.refreshFrameCalls)

        // 换目标后重新允许一次：新目标比例不同，再重绘一次。
        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1440, 1080)
        engine.reportFirstFrameReady()
        assertEquals(2, engine.refreshFrameCalls)
    }

    @Test
    fun `目标帧已上屏后失败回退不把原片比例套到目标帧`() = runTest {
        val controller = playingController()
        progress.holdFinds()

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        // 目标首帧已上屏：屏上这一帧属于目标，不是切集起点的旧画面。
        engine.reportFirstFrameReady()
        assertEquals(1080.0 / 1920.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)

        engine.reportPlaybackFailed()
        runCurrent()
        engine.reportPlaybackFailed()
        runCurrent()

        // 旧画面已不在屏上：回退不把原片比例亮在目标帧上，撤帧铺黑等原片重新出帧。
        assertTrue(controller.restoring.value)
        assertFalse(controller.surfacePresentation.value.showsPicture)
        assertNull(controller.surfacePresentation.value.aspectRatio)

        // 原片重新出帧：按原片比例显示。
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportFirstFrameReady()
        assertTrue(controller.surfacePresentation.value.showsPicture)
        assertEquals(1920.0 / 1080.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `目标未接管时失败回退保持屏上旧画面与旧比例`() = runTest {
        val controller = playingController()
        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        // 目标还没出帧：屏上仍是切集起点的旧画面。
        engine.reportPlaybackFailed()
        runCurrent()
        engine.reportPlaybackFailed()
        runCurrent()

        assertTrue(controller.restoring.value)
        assertTrue(controller.surfacePresentation.value.showsPicture)
        assertEquals(1920.0 / 1080.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `续播未落定前不重绘，落定后恰好重绘一次`() = runTest {
        val controller = playingController()
        progress.records["root/ep2.mkv"] = MediaProgress("root/ep2.mkv", 20_000, 600_000, 0)
        progress.holdFinds()
        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        // 采纳比例时续播位置还没查明：这一刻不重绘，刷新的帧回执会把就绪提前到续播 seek 之前。
        engine.reportFirstFrameReady()
        assertEquals(0, engine.refreshFrameCalls)

        // 续播 seek 落定后的那次采纳补上这一步：比例与切集起点的矩形不同，重绘恰好一次。
        progress.releaseFinds()
        runCurrent()
        assertEquals(20_000L, engine.seekPositions.last())
        engine.reportFirstFrameReady()
        assertFalse(controller.switching.value)
        assertEquals(1, engine.refreshFrameCalls)

        // 同一目标再出一帧不再重绘。
        engine.reportFramePresented()
        assertEquals(1, engine.refreshFrameCalls)
    }

    @Test
    fun `黑底期间切集没有起点比例也按目标矩形重绘一次`() = runTest {
        val controller = playingController("ep1.mkv", "ep2.mkv", "ep3.mkv")
        engine.reportPositionChanged(600_000, 600_000)
        // 片尾自动切集取消：按黑底等原片重新出帧，屏上没有可沿用的画面。
        engine.reportPlaybackEnded()
        assertTrue(controller.cancelSwitch())
        assertFalse(controller.surfacePresentation.value.showsPicture)
        assertEquals(0, engine.refreshFrameCalls)

        // 黑底期间切到下一集：切集起点没有比例，视图铺满容器。
        controller.next()
        assertNull(controller.surfacePresentation.value.aspectRatio)
        // 目标首帧上屏：矩形从铺满容器换成目标内接矩形，按新矩形重绘一次。
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        engine.reportFirstFrameReady()
        assertEquals(1, engine.refreshFrameCalls)
    }

    /** 控制层用即时调度，对齐生产的主线程 immediate。 */
    private fun TestScope.playingController(
        vararg names: String = arrayOf("ep1.mkv", "ep2.mkv"),
    ): PlaybackController {
        val controller = PlaybackController(
            engine,
            progress,
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            nowMillis = { testScheduler.currentTime },
            classifyPlaybackFailure = { null },
        )
        val files = names.map { MediaFile(name = it, location = "root/$it") }
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        return controller
    }

    private companion object {
        const val TOLERANCE = 0.0001
    }
}
