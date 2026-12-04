package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.playback.FakePlaybackEngine
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.TEST_ENTRY_GENERATION
import com.cc3301.ccplayer.playback.openPlaylistForTest
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 黑底层只读控制层派生的摆放结论：没有可显示的画面、比例还不知道、还在等屏幕方向，任一成立就铺黑底。
 * 界面不再自己组合判据，也不等播放核心按当前矩形出帧。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerBlackLayerTest {
    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    @Test
    fun `比例未知时铺黑`() = runTest {
        val controller = controller()
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(0, 0)
        runCurrent()
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `没有可显示画面时铺黑`() = runTest {
        val controller = controller()
        runCurrent()
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `比例到达让矩形从铺满变内接，黑底当即撤掉`() = runTest {
        val controller = controller()
        controller.onPicturePlacementFacts(1600, 1000, orientationPending = false)
        engine.layOut(1600, 900)
        engine.reportMediaLoaded()
        runCurrent()
        // 比例未知：即便画面可显示，黑底仍盖着（视图此刻铺满容器）。
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.reportVideoSizeChanged(1920, 1080)
        // 比例到达后，画面载体按新矩形确认下一帧才撤黑。
        engine.presentAsLaidOut(controller)
        runCurrent()

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `等屏幕方向期间铺黑`() = runTest {
        val controller = controller()
        controller.onPicturePlacementFacts(1600, 1000, orientationPending = false)
        engine.layOut(1600, 900)
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        engine.presentAsLaidOut(controller)
        runCurrent()
        assertFalse(controller.picturePlacement.value.blackLayer)
        controller.onPicturePlacementFacts(1600, 1000, orientationPending = true)
        assertTrue(controller.picturePlacement.value.blackLayer)
        controller.onPicturePlacementFacts(1600, 1000, orientationPending = false)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `撤帧后重新铺黑`() = runTest {
        val controller = controller()
        controller.onPicturePlacementFacts(1600, 900, orientationPending = false)
        engine.layOut(1600, 900)
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        engine.presentAsLaidOut(controller)
        runCurrent()
        assertFalse(controller.picturePlacement.value.blackLayer)
        controller.setRenderSurfaceAvailable(false)
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    private fun TestScope.controller(): PlaybackController {
        val controller = PlaybackController(
            engine,
            progress,
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            nowMillis = { testScheduler.currentTime },
            classifyPlaybackFailure = { null },
        ).also { engine.attachCarrier(it) }
        val files = listOf(MediaFile(name = "ep1.mkv", location = "root/ep1.mkv"))
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        return controller
    }
}
