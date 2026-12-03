package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.playback.FakePlaybackEngine
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.TEST_ENTRY_GENERATION
import com.cc3301.ccplayer.playback.VideoDisplaySize
import com.cc3301.ccplayer.playback.openPlaylistForTest
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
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
    fun `比例到达让矩形从铺满变内接，视口写入后撤黑`() = runTest {
        val controller = controller()
        controller.onPicturePlacementFacts(1600, 1000, orientationPending = false)
        engine.reportMediaLoaded()
        runCurrent()
        // 比例未知：即便画面可显示，黑底仍盖着（视图此刻铺满容器）。
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.reportVideoSizeChanged(1920, 1080)
        runCurrent()
        // 比例到了，视口还没写：仍然盖着，等播放核心按这块缓冲写入。
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.reportViewportWritten(VideoDisplaySize(1920, 1080))
        runCurrent()

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `换目标后视口尺寸不同，目标首帧上屏时先盖黑等写入`() = runTest {
        val controller = playingController()

        controller.next()
        engine.reportVideoSizeChanged(1280, 720)
        runCurrent()
        // 屏上还是旧画面：目标视口没写也不盖黑。
        assertFalse(controller.picturePlacement.value.blackLayer)

        engine.reportMediaLoaded()
        runCurrent()
        // 目标首帧接管屏面，播放核心还按 1920x1080 渲染：先盖住，写入新尺寸再露出。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.reportViewportWritten(VideoDisplaySize(1280, 720))
        runCurrent()
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `同一尺寸重复写入回报幂等`() = runTest {
        val controller = playingController()
        val settled = controller.picturePlacement.value

        engine.reportViewportWritten(VideoDisplaySize(1920, 1080))
        runCurrent()

        assertEquals(settled, controller.picturePlacement.value)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `同尺寸换目标不重发视口也不铺黑`() = runTest {
        val controller = playingController()

        controller.next()
        engine.reportVideoSizeChanged(1920, 1080)
        runCurrent()
        engine.reportMediaLoaded()
        runCurrent()

        // 显示尺寸没变：视口还是同一份，不进入待写入，也不盖黑。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.viewportPending)
        assertFalse(controller.picturePlacement.value.blackLayer)
        // 换目标没有带来新的写入回报：列里只有准备状态那一次。
        assertEquals(listOf(VideoDisplaySize(1920, 1080)), engine.viewportWriteReports)
    }

    @Test
    fun `等屏幕方向期间铺黑`() = runTest {
        val controller = controller()
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportViewportWritten(VideoDisplaySize(1920, 1080))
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
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportViewportWritten(VideoDisplaySize(1920, 1080))
        runCurrent()
        assertFalse(controller.picturePlacement.value.blackLayer)
        controller.setRenderSurfaceAvailable(false)
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    /** 屏上已经是目标画面、视口也写好的正常播放状态。 */
    private fun TestScope.playingController(): PlaybackController {
        val controller = controller()
        controller.onPicturePlacementFacts(1600, 1000, orientationPending = false)
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        engine.reportViewportWritten(VideoDisplaySize(1920, 1080))
        return controller
    }

    private fun TestScope.controller(): PlaybackController {
        val controller = PlaybackController(
            engine,
            progress,
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            nowMillis = { testScheduler.currentTime },
            classifyPlaybackFailure = { null },
        )
        val files = listOf(
            MediaFile(name = "ep1.mkv", location = "root/ep1.mkv"),
            MediaFile(name = "ep2.mkv", location = "root/ep2.mkv"),
        )
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        return controller
    }
}
