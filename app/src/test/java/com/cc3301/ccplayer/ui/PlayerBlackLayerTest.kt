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
 * 黑底层只读控制层派生的摆放结论：没有可显示的画面、比例还不知道、还在等屏幕方向，或黑底盖着而
 * 播放核心还没按当前矩形出过帧，就铺黑底。界面不再自己组合判据。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerBlackLayerTest {
    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    @Test
    fun `比例到达但视口帧还没出过时继续盖住`() = runTest {
        val controller = controller()
        // 首帧就绪、比例已知，播放核心还没按内接矩形出过一帧。
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        runCurrent()
        assertTrue(controller.surfacePresentation.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `播放核心按当前几何出过一帧就撤黑`() = runTest {
        val controller = controller()
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        runCurrent()
        controller.onPictureFrameDrawn()
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `比例到达让矩形从铺满变内接，黑底等新矩形出过一帧`() = runTest {
        val controller = controller()
        controller.onPictureContainerResized(1600, 1000)
        engine.reportMediaLoaded()
        runCurrent()
        // 比例未知：播放核心按铺满容器出过一帧，此刻仍铺黑。
        controller.onPictureFrameDrawn()
        assertTrue(controller.picturePlacement.value.blackLayer)
        // 比例到达：视图从铺满换成内接矩形，矩形变了，视口帧就绪随之作废。
        engine.reportVideoSizeChanged(1920, 1080)
        runCurrent()
        assertTrue(controller.surfacePresentation.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)
        // 按新矩形出过一帧才撤黑。
        controller.onPictureFrameDrawn()
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `比例未知时铺黑`() = runTest {
        val controller = controller()
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(0, 0)
        runCurrent()
        controller.onPictureFrameDrawn()
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `等屏幕方向期间铺黑`() = runTest {
        val controller = controller()
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        runCurrent()
        controller.onPictureFrameDrawn()
        assertFalse(controller.picturePlacement.value.blackLayer)
        controller.setOrientationWaitPending(true)
        assertTrue(controller.picturePlacement.value.blackLayer)
        controller.setOrientationWaitPending(false)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `撤帧后重新铺黑，等新帧出过才撤`() = runTest {
        val controller = controller()
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        runCurrent()
        controller.onPictureFrameDrawn()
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
        )
        val files = listOf(MediaFile(name = "ep1.mkv", location = "root/ep1.mkv"))
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        return controller
    }
}
