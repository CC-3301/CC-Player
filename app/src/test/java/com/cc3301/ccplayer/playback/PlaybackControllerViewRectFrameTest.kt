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
 * 窗口尺寸重设时的撤帧：屏上那一帧按旧矩形渲染，显示在新矩形上会被拉伸。
 *
 * 屏上是当前加载自己的画面时，重设窗口即撤掉那一帧、静默铺黑，等变化之后按新矩形到达的帧再撤黑；
 * 切集沿用屏幕末帧、片尾与已到结尾、会话结束这几种情况下没有后续新帧，不撤。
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
        controller.onPicturePlacementFacts(VIEW_RECT_WIDTH, VIEW_RECT_HEIGHT, orientationPending = false)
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

    /** 真机转屏与窗口变化：容器按新尺寸提交，视图按新矩形布局并把新矩形报给控制层。 */
    private fun resizeTo(controller: PlaybackController, width: Int, height: Int) {
        controller.onPicturePlacementFacts(width, height, orientationPending = false)
        controller.onViewRectChanged(width, height)
    }

    @Test
    fun `目标帧上屏后重设窗口撤掉那一帧`() = runTest {
        val controller = playingController()
        assertTrue(controller.picturePlacement.value.showsPicture)

        resizeTo(controller, RESIZED_WIDTH, RESIZED_HEIGHT)

        // 旧帧显示在新矩形上会被压扁：撤掉它、铺黑，等变化之后到达的新帧。
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)
        // 转屏这层黑是静默的：不显示缓冲提示。
        assertTrue(controller.quietBlack.value)
    }

    @Test
    fun `重设窗口后按新矩形到达的帧才撤黑`() = runTest {
        val controller = playingController()
        resizeTo(controller, RESIZED_WIDTH, RESIZED_HEIGHT)
        assertFalse(controller.picturePlacement.value.showsPicture)

        // 新帧按新矩形进纹理：视图布局与回报的矩形都是重设之后的那个。
        engine.layOut(RESIZED_WIDTH, RESIZED_HEIGHT)
        engine.presentAsLaidOut(controller)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
        assertEquals(RESIZED_WIDTH.toFloat(), controller.picturePlacement.value.viewport.width, 0.5f)
    }

    @Test
    fun `切集沿用屏幕末帧时重设窗口不撤帧`() = runTest {
        val controller = playingController()
        controller.next()
        assertTrue(controller.picturePlacement.value.showsPicture)

        resizeTo(controller, RESIZED_WIDTH, RESIZED_HEIGHT)

        // 屏上是切集前的末帧：沿用屏幕末帧的行为不变，不撤帧、不铺黑。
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

    @Test
    fun `片尾暂停态重设窗口不撤帧`() = runTest {
        val controller = playingController()
        engine.reportPositionChanged(END_POSITION_MILLIS, END_POSITION_MILLIS)
        controller.pause()
        assertTrue(controller.atEpisodeEnd)
        assertTrue(controller.picturePlacement.value.showsPicture)

        resizeTo(controller, RESIZED_WIDTH, RESIZED_HEIGHT)

        // 片尾没有后续新帧，也不会补刷新：撤掉末帧就再也撤不回黑底。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `睡眠定时在集尾暂停后重设窗口不撤帧`() = runTest {
        val controller = playingController()
        // 睡眠定时「本集结束」：播完时停在末帧并按暂停收尾。
        controller.startSleepTimer(SleepTimerOption.EndOfEpisode)
        engine.reportPlaybackEnded()
        assertTrue(controller.atEpisodeEnd)
        assertTrue(controller.picturePlacement.value.showsPicture)

        resizeTo(controller, RESIZED_WIDTH, RESIZED_HEIGHT)

        // 停住的末帧没有后续新帧可等：撤了就再也撤不回黑底。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `会话结束后重设窗口不撤帧`() = runTest {
        val controller = playingController()
        controller.setAutoPlayNext(false)
        engine.reportPlaybackEnded()
        assertTrue(controller.picturePlacement.value.showsPicture)

        resizeTo(controller, RESIZED_WIDTH, RESIZED_HEIGHT)

        // 会话结束同样是末帧停着：撤了就再也没有新帧来撤黑。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    private companion object {
        const val VIEW_RECT_WIDTH = 1600
        const val VIEW_RECT_HEIGHT = 900
        const val RESIZED_WIDTH = 1280
        const val RESIZED_HEIGHT = 720
        const val END_POSITION_MILLIS = 600_000L
    }
}
