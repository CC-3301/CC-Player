package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Surface 重挂与回前台的恢复：每次恢复只发一次位置中性刷新，回执到达即收尾。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SurfaceRestoreRefreshTest {
    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    @Test
    fun `恢复每次进入只发一次位置中性重绘`() = runTest {
        val controller = pausedController()
        controller.setRenderSurfaceAvailable(false)
        controller.setRenderSurfaceAvailable(true)
        runCurrent()
        assertEquals(1, engine.refreshFrameCalls)
        // 回执已到，这次恢复收尾；下一次 Surface 重挂是新的一次恢复，重新允许一次。
        controller.setRenderSurfaceAvailable(false)
        controller.setRenderSurfaceAvailable(true)
        runCurrent()
        assertEquals(2, engine.refreshFrameCalls)
    }

    @Test
    fun `恢复期间退后台再回前台不补第二次重绘`() = runTest {
        val controller = pausedController()
        // 回执不来：这次恢复的刷新还在路上。
        engine.refreshEmitsFrame = false
        controller.setRenderSurfaceAvailable(false)
        controller.setRenderSurfaceAvailable(true)
        runCurrent()
        assertEquals(1, engine.refreshFrameCalls)
        // 退后台只收计时；回前台重进同一次恢复，不再补一次。
        controller.setAppInForeground(false)
        controller.setAppInForeground(true)
        runCurrent()
        assertEquals(1, engine.refreshFrameCalls)
    }

    @Test
    fun `Surface 销毁作废在途恢复重绘，重新挂载仍发出一次`() = runTest {
        val controller = pausedController()
        // 刷新回执不来：这一次恢复的重绘还在路上。
        engine.refreshEmitsFrame = false
        controller.setRenderSurfaceAvailable(false)
        controller.setRenderSurfaceAvailable(true)
        runCurrent()
        assertEquals(1, engine.refreshFrameCalls)
        // 回帧前 Surface 销毁：这一块 Surface 上的恢复等待作废。
        controller.setRenderSurfaceAvailable(false)
        controller.setRenderSurfaceAvailable(true)
        runCurrent()
        // 重新挂载是另一次恢复，仍发一次刷新，不靠 3 秒无帧翻转兜底。
        assertEquals(2, engine.refreshFrameCalls)
        assertEquals(0, engine.flipVideoOutputCalls)
    }

    private fun TestScope.controller(): PlaybackController = PlaybackController(
        engine,
        progress,
        CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        nowMillis = { testScheduler.currentTime },
        classifyPlaybackFailure = { null },
    )

    private fun TestScope.pausedController(): PlaybackController {
        val controller = controller()
        val files = listOf(
            MediaFile(name = "ep1.mkv", location = "root/ep1.mkv"),
            MediaFile(name = "ep2.mkv", location = "root/ep2.mkv"),
        )
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        controller.onPictureContainerResized(1600, 900)
        engine.reportMediaLoaded()
        engine.reportVideoSizeChanged(1600, 900)
        controller.pause()
        engine.reportPauseChanged(true)
        return controller
    }
}
