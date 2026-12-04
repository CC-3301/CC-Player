package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面容器尺寸变化：当场提交几何，不等待、不补重绘。
 *
 * 播放核心视口固定为视频显示尺寸，容器尺寸变化只改画面视图矩形，缩放由画面载体采样完成。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerPictureGeometryTest {
    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    @Test
    fun `容器尺寸变化当场提交几何`() = runTest {
        val controller = playingController()

        controller.onPicturePlacementFacts(RESIZED_WIDTH, RESIZED_HEIGHT, orientationPending = false)

        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
        assertEquals(RESIZED_HEIGHT.toFloat(), controller.picturePlacement.value.containerHeight)
    }

    @Test
    fun `暂停态转屏也当场提交几何`() = runTest {
        val controller = pausedController()

        controller.onPicturePlacementFacts(RESIZED_WIDTH, RESIZED_HEIGHT, orientationPending = false)

        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
        // 暂停态停下后比例直接正确：内接矩形按新容器重算。
        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.viewport.width, 0.5f)
    }

    @Test
    fun `连续尺寸变化每次都当场按最新尺寸提交`() = runTest {
        val controller = playingController()

        controller.onPicturePlacementFacts(RESIZED_WIDTH, RESIZED_HEIGHT, orientationPending = false)
        controller.onPicturePlacementFacts(RESIZED_WIDTH + 100, RESIZED_HEIGHT, orientationPending = false)

        assertEquals((RESIZED_WIDTH + 100).toFloat(), controller.picturePlacement.value.containerWidth)
    }

    @Test
    fun `容器尺寸变化不请求重绘`() = runTest {
        val controller = pausedController()

        controller.onPicturePlacementFacts(RESIZED_WIDTH, RESIZED_HEIGHT, orientationPending = false)
        controller.onPicturePlacementFacts(CONTAINER_WIDTH, CONTAINER_HEIGHT, orientationPending = false)

        assertEquals(0, engine.refreshFrameCalls)
        assertTrue(engine.seekPositions.isEmpty())
    }

    @Test
    fun `容器尺寸变化不动播放核心视口`() = runTest {
        val controller = playingController()

        controller.onPicturePlacementFacts(RESIZED_WIDTH, RESIZED_HEIGHT, orientationPending = false)

        // 视口只跟视频显示尺寸，容器怎么变都不改这一份事实。
        assertEquals(VideoDisplaySize(1920, 1080), controller.videoDisplaySize.value)
    }

    @Test
    fun `容器尺寸变化只改视图矩形`() = runTest {
        val controller = playingController()
        val before = controller.picturePlacement.value.viewport

        controller.onPicturePlacementFacts(RESIZED_WIDTH, RESIZED_HEIGHT, orientationPending = false)

        val after = controller.picturePlacement.value.viewport
        // 同一段 16:9 的视频按新容器重新内接：尺寸与位置都随容器重算，比例不变。
        assertEquals(16.0 / 9.0, (after.width / after.height).toDouble(), RATIO_TOLERANCE)
        assertTrue(after.width != before.width || after.height != before.height)
        assertEquals(0f, after.left, 0.5f)
    }

    @Test
    fun `黑底已撤时容器尺寸变化不重新铺黑`() = runTest {
        val controller = playingController()
        assertFalse(controller.picturePlacement.value.blackLayer)

        controller.onPicturePlacementFacts(RESIZED_WIDTH, RESIZED_HEIGHT, orientationPending = false)

        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    private fun TestScope.controller(): PlaybackController = PlaybackController(
        engine,
        progress,
        CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        nowMillis = { testScheduler.currentTime },
        classifyPlaybackFailure = { null },
    ).also { engine.attachCarrier(it) }

    private fun TestScope.playingController(): PlaybackController {
        val controller = controller()
        val files = listOf(
            MediaFile(name = "ep1.mkv", location = "root/ep1.mkv"),
            MediaFile(name = "ep2.mkv", location = "root/ep2.mkv"),
        )
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        controller.onPicturePlacementFacts(CONTAINER_WIDTH, CONTAINER_HEIGHT, orientationPending = false)
        // 16:9 视频在 1600×1000 容器里的内接矩形：视图按它布局。
        engine.layOut(1600, 900)
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        return controller
    }

    private fun TestScope.pausedController(): PlaybackController {
        val controller = playingController()
        controller.pause()
        engine.reportPauseChanged(true)
        return controller
    }

    private companion object {
        const val CONTAINER_WIDTH = 1600
        const val CONTAINER_HEIGHT = 1000
        const val RESIZED_WIDTH = 900
        const val RESIZED_HEIGHT = 1600
        const val RATIO_TOLERANCE = 0.0001
    }
}
