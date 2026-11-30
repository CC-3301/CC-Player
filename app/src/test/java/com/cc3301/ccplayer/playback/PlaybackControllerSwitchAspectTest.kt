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
    fun `切集失败回退仍按原比例显示旧画面`() = runTest {
        val controller = playingController()
        progress.holdFinds()

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        engine.reportFirstFrameReady()
        assertEquals(1080.0 / 1920.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)

        engine.reportPlaybackFailed()
        runCurrent()
        engine.reportPlaybackFailed()
        runCurrent()

        // 回退摆回切集起点的旧画面：屏上还是那一帧，比例也还是原片的。
        assertTrue(controller.restoring.value)
        assertTrue(controller.surfacePresentation.value.showsPicture)
        assertEquals(1920.0 / 1080.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)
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
