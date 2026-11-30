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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面容器尺寸变化：暂停态在变化停止后补一次位置中性重绘，播放态不补、由播放推进自然出新帧。
 * 静默窗口内只按最后一次尺寸补一次，同一段变化至多一次，不改播放位置、不重新出声。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerSurfaceResizeTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    @Test
    fun `暂停态尺寸变化停止后补一次位置中性重绘`() = runTest {
        val controller = pausedController()

        controller.onPictureContainerResized()
        runCurrent()
        // 静默窗口内不出手：连续变化还在继续。
        assertEquals(0, engine.refreshFrameCalls)

        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS - 1)
        runCurrent()
        assertEquals(0, engine.refreshFrameCalls)

        advanceTimeBy(1)
        runCurrent()

        assertEquals(1, engine.refreshFrameCalls)
        // 位置中性：不 seek，不改播放位置，状态仍是暂停。
        assertTrue(engine.seekPositions.isEmpty())
        assertEquals(PlaybackState.Paused, controller.state.value)
    }

    @Test
    fun `同一段连续尺寸变化只补一次，静默后不再重复`() = runTest {
        val controller = pausedController()

        controller.onPictureContainerResized()
        advanceTimeBy(100)
        runCurrent()
        controller.onPictureContainerResized()
        advanceTimeBy(100)
        runCurrent()
        controller.onPictureContainerResized()
        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS)
        runCurrent()

        assertEquals(1, engine.refreshFrameCalls)

        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS * 4)
        runCurrent()
        assertEquals(1, engine.refreshFrameCalls)
    }

    @Test
    fun `播放态尺寸变化不补重绘`() = runTest {
        val controller = playingController()

        controller.onPictureContainerResized()
        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS * 2)
        runCurrent()

        // 由播放推进自然出新帧，不补位置中性重绘。
        assertEquals(0, engine.refreshFrameCalls)
        assertTrue(engine.seekPositions.isEmpty())
    }

    @Test
    fun `静默窗口内恢复播放则不刷新`() = runTest {
        val controller = pausedController()

        controller.onPictureContainerResized()
        advanceTimeBy(100)
        runCurrent()
        controller.resume()
        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS * 2)
        runCurrent()

        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `片尾暂停不刷新`() = runTest {
        val controller = playingController()
        engine.reportPositionChanged(600_000, 600_000)
        controller.pause()
        assertTrue(controller.atEpisodeEnd)

        controller.onPictureContainerResized()
        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS * 2)
        runCurrent()

        assertEquals(0, engine.refreshFrameCalls)
    }

    @Test
    fun `切集等目标帧期间不刷新`() = runTest {
        val controller = playingController()

        controller.next()
        assertTrue(controller.switching.value)

        controller.onPictureContainerResized()
        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS * 2)
        runCurrent()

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

        controller.onPictureContainerResized()
        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS * 2)
        runCurrent()

        // 同一次恢复只发一次刷新：尺寸变化不在这上面再加一次。
        assertEquals(1, engine.refreshFrameCalls)
    }

    @Test
    fun `没有可渲染画面时不补尺寸重绘`() = runTest {
        val controller = pausedController()
        controller.setRenderSurfaceAvailable(false)

        controller.onPictureContainerResized()
        advanceTimeBy(PlaybackController.SURFACE_RESIZE_SILENCE_MILLIS * 2)
        runCurrent()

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
        engine.reportMediaLoaded()
        return controller
    }

    private fun TestScope.pausedController(): PlaybackController {
        val controller = playingController()
        controller.pause()
        engine.reportPauseChanged(true)
        return controller
    }
}
