package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面容器尺寸变化：先进几何稳定窗口，窗口内不再变才提交几何；连续变化最长按上限强制提交一次。
 * 几何变化的重绘排在新视口尺寸下发给播放核心之后；暂停态补一次，回执未到之前不重复请求。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerSurfaceResizeTest {
    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    @Test
    fun `暂停态尺寸变化在稳定窗口到期后提交几何`() = runTest {
        val controller = pausedController()
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        runCurrent()
        // 稳定窗口内不出手：连续变化还在继续，几何仍是上一次提交的。
        assertEquals(CONTAINER_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_STABLE_MILLIS - 1)
        runCurrent()
        assertEquals(CONTAINER_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
    }

    @Test
    fun `几何变化的重绘排在新视口尺寸下发之后`() = runTest {
        val controller = pausedController()
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_STABLE_MILLIS)
        runCurrent()
        // 几何已提交，但新尺寸还没下发给播放核心：此刻刷新必然按旧视口重解。
        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
        assertEquals(0, engine.refreshFrameCalls)
        // 尺寸下发完成之后才补这一次重绘。
        controller.onViewportSizeApplied()
        assertEquals(1, engine.refreshFrameCalls)
        // 重复回调不再补一次。
        controller.onViewportSizeApplied()
        assertEquals(1, engine.refreshFrameCalls)
        // 位置中性：不 seek，不改播放位置，状态仍是暂停。
        assertTrue(engine.seekPositions.isEmpty())
        assertEquals(PlaybackState.Paused, controller.state.value)
    }

    @Test
    fun `连续变化最长按上限强制提交一次`() = runTest {
        val controller = pausedController()
        // 分屏拖拽：每 50 毫秒变一次，稳定窗口永远等不到。
        var width = RESIZED_WIDTH
        repeat(5) {
            controller.onPictureContainerResized(width, RESIZED_HEIGHT)
            width += 20
            advanceTimeBy(50)
            runCurrent()
        }
        // 到上限按当前尺寸提交一次，画面不冻住。
        assertEquals((width - 20).toFloat(), controller.picturePlacement.value.containerWidth)
        controller.onViewportSizeApplied()
        assertEquals(1, engine.refreshFrameCalls)
    }

    @Test
    fun `同一段连续变化只提交一次并只重绘一次`() = runTest {
        val controller = pausedController()
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(40)
        runCurrent()
        controller.onPictureContainerResized(RESIZED_WIDTH + 40, RESIZED_HEIGHT)
        advanceTimeBy(40)
        runCurrent()
        controller.onPictureContainerResized(RESIZED_WIDTH + 80, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_STABLE_MILLIS)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(1, engine.refreshFrameCalls)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS * 4)
        runCurrent()
        assertEquals(1, engine.refreshFrameCalls)
    }

    @Test
    fun `回执未到之前不重复请求重绘`() = runTest {
        val controller = pausedController()
        // 刷新不补帧上屏回执：这一次重绘的回执还在路上。
        engine.refreshEmitsFrame = false
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(1, engine.refreshFrameCalls)
        controller.onPictureContainerResized(RESIZED_WIDTH + 100, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(1, engine.refreshFrameCalls)
        // 回执到达：下一次几何变化重新允许一次。
        engine.reportFramePresented()
        controller.onPictureContainerResized(RESIZED_WIDTH + 200, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(2, engine.refreshFrameCalls)
    }

    @Test
    fun `画面矩形尺寸没变时不欠重绘`() = runTest {
        val controller = pausedController()
        // 比例 16:9、容器 1600x1000：画面矩形按宽度内接，高 900。
        assertEquals(
            16.0 / 9.0,
            controller.picturePlacement.value.videoAspectRatio!!,
            RATIO_TOLERANCE,
        )
        // 容器变高：矩形仍按宽度内接，尺寸不变，播放核心的视口不需要重解。
        controller.onPictureContainerResized(CONTAINER_WIDTH, CONTAINER_HEIGHT + 100)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS)
        runCurrent()
        assertEquals((CONTAINER_HEIGHT + 100).toFloat(), controller.picturePlacement.value.containerHeight)
        assertEquals(900f, controller.picturePlacement.value.viewport.height, 0.001f)
        controller.onViewportSizeApplied()
        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `几何提交作废视口帧就绪，按新几何出过一帧才撤黑`() = runTest {
        val controller = pausedController()
        controller.onPictureFrameDrawn()
        assertFalse(controller.picturePlacement.value.blackLayer)
        // 等屏幕方向：黑底盖起来。
        controller.setOrientationWaitPending(true)
        assertTrue(controller.picturePlacement.value.blackLayer)
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS)
        runCurrent()
        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
        // 方向等到了，但新几何还没出过一帧：黑底继续盖着。
        controller.setOrientationWaitPending(false)
        assertTrue(controller.picturePlacement.value.blackLayer)
        controller.onPictureFrameDrawn()
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `纯位移不欠重绘，盖着的黑底按已有就绪撤`() = runTest {
        val controller = pausedController()
        controller.onPictureFrameDrawn()
        assertFalse(controller.picturePlacement.value.blackLayer)
        // 等屏幕方向：黑底盖起来，已经出过的那一帧仍就绪。
        controller.setOrientationWaitPending(true)
        assertTrue(controller.picturePlacement.value.blackLayer)
        // 容器变高但画面矩形尺寸不变：只是位置变了，缓冲仍然有效。
        controller.onPictureContainerResized(CONTAINER_WIDTH, CONTAINER_HEIGHT + 100)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS)
        runCurrent()
        assertEquals((CONTAINER_HEIGHT + 100).toFloat(), controller.picturePlacement.value.containerHeight)
        // 方向等到了：不需要新帧，黑底当即撤掉，也不欠重绘。
        controller.setOrientationWaitPending(false)
        assertFalse(controller.picturePlacement.value.blackLayer)
        controller.onViewportSizeApplied()
        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `播放态尺寸变化不补重绘`() = runTest {
        val controller = playingController()
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS * 2)
        runCurrent()
        controller.onViewportSizeApplied()
        // 由播放推进自然出新帧，不补位置中性重绘。
        assertEquals(0, engine.refreshFrameCalls)
        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.containerWidth)
        assertTrue(engine.seekPositions.isEmpty())
    }

    @Test
    fun `稳定窗口内恢复播放则不补重绘`() = runTest {
        val controller = pausedController()
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(40)
        runCurrent()
        controller.resume()
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS * 2)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `片尾暂停不补重绘`() = runTest {
        val controller = playingController()
        engine.reportPositionChanged(600_000, 600_000)
        controller.pause()
        assertTrue(controller.atEpisodeEnd)
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS * 2)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `切集等目标帧期间不补重绘`() = runTest {
        val controller = playingController()
        controller.next()
        assertTrue(controller.switching.value)
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS * 2)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `恢复等新帧期间不补尺寸重绘`() = runTest {
        val controller = pausedController()
        engine.refreshEmitsFrame = false
        // 重挂进入等新帧恢复：它自己已经发过一次刷新，还没等到回执。
        controller.setRenderSurfaceAvailable(false)
        controller.setRenderSurfaceAvailable(true)
        runCurrent()
        assertEquals(1, engine.refreshFrameCalls)
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS * 2)
        runCurrent()
        controller.onViewportSizeApplied()
        // 同一次恢复只发一次刷新：尺寸变化不在这上面再加一次。
        assertEquals(1, engine.refreshFrameCalls)
    }

    @Test
    fun `没有可渲染画面时不补尺寸重绘`() = runTest {
        val controller = pausedController()
        controller.setRenderSurfaceAvailable(false)
        controller.onPictureContainerResized(RESIZED_WIDTH, RESIZED_HEIGHT)
        advanceTimeBy(PlaybackController.PICTURE_GEOMETRY_MAX_WAIT_MILLIS * 2)
        runCurrent()
        controller.onViewportSizeApplied()
        assertEquals(0, engine.refreshFrameCalls)
    }

    private fun TestScope.controller(): PlaybackController {
        engine.callbackScope = this
        return PlaybackController(
            engine,
            progress,
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            nowMillis = { testScheduler.currentTime },
            classifyPlaybackFailure = { null },
        )
    }

    private fun TestScope.playingController(): PlaybackController {
        val controller = controller()
        val files = listOf(
            MediaFile(name = "ep1.mkv", location = "root/ep1.mkv"),
            MediaFile(name = "ep2.mkv", location = "root/ep2.mkv"),
        )
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        // 进页首次尺寸当场提交，之后的变化才走稳定窗口。
        controller.onPictureContainerResized(CONTAINER_WIDTH, CONTAINER_HEIGHT)
        // 进页首次几何提交也欠一次重绘，真实链路由画面载体的尺寸变化兑现；这里先兑现掉。
        controller.onViewportSizeApplied()
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1920, 1080)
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
