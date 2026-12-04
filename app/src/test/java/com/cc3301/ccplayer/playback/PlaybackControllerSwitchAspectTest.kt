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
 * 切集的画面比例时间点：目标首帧上屏即换比例，只换视图矩形、不重绘；失败回退仍用旧比例。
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
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)

        // 续播位置还没查明：就绪要等续播 seek，但屏上已经是目标画面，比例当场换新。
        engine.reportFirstFrameReady()

        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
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
        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `切集切换到不同比例不重绘`() = runTest {
        val controller = playingController("ep1.mkv", "ep2.mkv", "ep3.mkv")

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        val fadesBefore = engine.fadeInDurations.size

        engine.reportFirstFrameReady()

        // 目标首帧上屏就切到目标比例：只换视图矩形，不请求播放核心重画。
        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
        assertEquals(0, engine.refreshFrameCalls)
        // 不因此下发 seek，也不重新淡入。
        assertTrue(engine.seekPositions.isEmpty())
        assertEquals(fadesBefore, engine.fadeInDurations.size)

        // 同一目标再出一帧也不重绘。
        engine.reportFramePresented()
        assertEquals(0, engine.refreshFrameCalls)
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
        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)

        engine.reportPlaybackFailed()
        runCurrent()
        engine.reportPlaybackFailed()
        runCurrent()

        // 旧画面已不在屏上：回退不把原片比例亮在目标帧上，撤帧铺黑等原片重新出帧。
        assertTrue(controller.restoring.value)
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertNull(controller.picturePlacement.value.aspectRatio)

        // 原片重新出帧：按原片比例显示。
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportFirstFrameReady()
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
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
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `黑底期间切集不沿用起点比例也不重绘`() = runTest {
        val controller = playingController("ep1.mkv", "ep2.mkv", "ep3.mkv")
        engine.reportPositionChanged(600_000, 600_000)
        // 片尾自动切集取消：按黑底等原片重新出帧，屏上没有可沿用的画面。
        engine.reportPlaybackEnded()
        assertTrue(controller.cancelSwitch())
        assertFalse(controller.picturePlacement.value.showsPicture)

        // 黑底期间切到下一集：切集起点没有比例，视图铺满容器。
        controller.next()
        assertNull(controller.picturePlacement.value.aspectRatio)

        // 目标比例到达：黑底盖着，视图矩形先换成目标内接矩形。
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        // 9:16 的视频在 1600×900 容器里的内接矩形：视图按它布局。
        engine.layOut(506, 900)

        engine.reportFirstFrameReady()
        // 内容信号只到就绪：屏上出画面只认画面载体的「画面已就位」。
        engine.presentAsLaidOut(controller)

        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
        assertEquals(0, engine.refreshFrameCalls)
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
        ).also { engine.attachCarrier(it) }
        val files = names.map { MediaFile(name = it, location = "root/$it") }
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        controller.onPicturePlacementFacts(1600, 900, orientationPending = false)
        engine.layOut(1600, 900)
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        return controller
    }

    private companion object {
        const val TOLERANCE = 0.0001
    }
}
