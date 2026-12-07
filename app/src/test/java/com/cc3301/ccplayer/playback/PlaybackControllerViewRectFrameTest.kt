package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 窗口尺寸重设时的撤帧：屏上那一帧按旧矩形渲染，显示在新矩形上会被拉伸。
 *
 * 屏上是当前加载自己的画面时，重设窗口即撤掉那一帧、铺黑，等变化之后到达的新帧再撤黑；
 * 切集沿用旧画面的路径不变（ADR-0055、ADR-0058）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerViewRectFrameTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    private fun TestScope.controller(): PlaybackController = PlaybackController(
        engine,
        progress,
        CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        nowMillis = { testScheduler.currentTime },
        classifyPlaybackFailure = { null },
    ).also { engine.attachCarrier(it) }

    private fun TestScope.open(controller: PlaybackController, vararg names: String) {
        val files = names.map { MediaFile(name = it, location = "root/$it") }
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        controller.onPicturePlacementFacts(CONTAINER_WIDTH, CONTAINER_HEIGHT, orientationPending = false)
        engine.layOut(VIEW_RECT_WIDTH, VIEW_RECT_HEIGHT)
    }

    /** 起播第一集：屏上是当前加载自己的画面，比例 16:9。 */
    private fun TestScope.playingController(): PlaybackController {
        val controller = controller()
        open(controller, "a.mkv", "b.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        return controller
    }

    @Test
    fun `目标帧上屏后重设窗口撤掉那一帧`() = runTest {
        val controller = playingController()
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.onViewRectChanged(RESIZED_WIDTH, RESIZED_HEIGHT)

        // 旧帧显示在新矩形上会被压扁：撤掉它、铺黑，等变化之后到达的新帧。
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `重设窗口后新帧上屏再撤黑`() = runTest {
        val controller = playingController()
        controller.onViewRectChanged(RESIZED_WIDTH, RESIZED_HEIGHT)
        assertFalse(controller.picturePlacement.value.showsPicture)

        engine.presentAsLaidOut(controller)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `切集沿用旧画面时重设窗口不撤帧`() = runTest {
        val controller = playingController()
        controller.next()
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.onViewRectChanged(RESIZED_WIDTH, RESIZED_HEIGHT)

        // 屏上是切集前的原片画面：沿用旧画面的行为不变，不撤帧、不铺黑。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `窗口尺寸没变时不撤帧`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        // 先按这个矩形下发过一次窗口尺寸：此后同一个矩形不再重设。
        controller.onViewRectChanged(VIEW_RECT_WIDTH, VIEW_RECT_HEIGHT)
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.onViewRectChanged(VIEW_RECT_WIDTH, VIEW_RECT_HEIGHT)

        // 没有下发新尺寸，屏上那一帧与新窗口无关节：不撤帧、不铺黑。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    private companion object {
        const val CONTAINER_WIDTH = 1600
        const val CONTAINER_HEIGHT = 900
        const val VIEW_RECT_WIDTH = 1600
        const val VIEW_RECT_HEIGHT = 900
        const val RESIZED_WIDTH = 900
        const val RESIZED_HEIGHT = 1600
    }
}
