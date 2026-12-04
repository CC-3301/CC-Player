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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 撤黑只认画面载体产出的「画面已就位」：内容信号只说明可以出画面，
 * 不说明视图矩形、缓冲与纹理帧都已跟上。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerPresentedFrameTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    private fun TestScope.controller(): PlaybackController = PlaybackController(
        engine,
        progress,
        CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        nowMillis = { testScheduler.currentTime },
        classifyPlaybackFailure = { null },
    )

    /** 测试里的画面载体：帧上屏时把「画面已就位」报给控制层。 */
    private fun attachCarrier(controller: PlaybackController) {
        engine.pictureCarrier = { engine.presentAsLaidOut(controller) }
    }

    private fun TestScope.open(controller: PlaybackController, vararg names: String) {
        val files = names.map { MediaFile(name = it, location = "root/$it") }
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        // 16:9 的横屏容器：摆放给出的画面矩形就是 1600×900，视图按它布局。
        controller.onPicturePlacementFacts(1600, 900, orientationPending = false)
        engine.layOut(1600, 900)
    }

    /** 起播第一集：屏上已有画面，作为撤帧与换目标之前的正常播放状态。 */
    private fun TestScope.playingController(): PlaybackController {
        val controller = controller()
        attachCarrier(controller)
        open(controller, "a.mkv", "b.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        return controller
    }

    @Test
    fun `内容信号就绪后仍盖黑，画面载体确认帧才撤黑`() = runTest {
        // 播放核心报了就绪，纹理里还没有帧。
        val controller = controller()
        open(controller, "a.mkv")

        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.presentAsLaidOut(controller)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)
    }

    @Test
    fun `黑底期间比例到达不作废载体已确认的帧`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        engine.reportMediaLoaded()

        // 帧先到、比例还没到：载体那次确认先记下，屏上仍是黑底。
        engine.presentAsLaidOut(controller)
        val discards = controller.frameDiscards.value
        assertFalse(controller.picturePlacement.value.showsPicture)

        // 比例到达：矩形本来就是摆好的那个，没有新布局回报，作废帧与丢确认都会让屏一直黑着。
        engine.reportVideoSizeChanged(1920, 1080)

        assertEquals(discards, controller.frameDiscards.value)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `视图还是旧矩形时载体确认帧不撤黑`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        controller.onPicturePlacementFacts(1600, 2560, orientationPending = false)
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        // 帧已进纹理，视图还是铺满容器的旧矩形：这时撤黑会露出一帧拉伸的画面。
        controller.onPicturePresented(1600, 2560)

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)

        // 布局跟上摆放矩形（16:9 视频在 1600×2560 容器里的内接矩形）：同一个帧的回报这一次放行。
        controller.onPicturePresented(1600, 900)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `文件没打开前画面载体的帧不算数`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")

        engine.presentAsLaidOut(controller)

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `比例未知时载体确认的帧不算有画面，比例到达后才采纳`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        engine.reportMediaLoaded()

        engine.presentAsLaidOut(controller)

        // 屏上有帧，但这一帧没有可显示的几何：不算有画面，黑底保持并显示加载态。
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.reportVideoSizeChanged(1920, 1080)
        engine.presentAsLaidOut(controller)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `比例晚于帧到达时，比例一到就采纳画面`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        engine.reportMediaLoaded()

        // 帧先到、比例还没到：先不采纳。
        engine.presentAsLaidOut(controller)
        assertFalse(controller.picturePlacement.value.showsPicture)

        engine.reportVideoSizeChanged(1920, 1080)

        // 不等下一帧：比例到达即采纳（暂停态没有新帧也不会一直黑着）。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `载体确认作废之后，比例到达不再采纳旧的那一次`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        engine.presentAsLaidOut(controller)
        assertTrue(controller.picturePlacement.value.showsPicture)

        // 播放态回前台撤帧：画面由有变无，载体已有的确认作废。
        controller.setAppInForeground(false)
        controller.setAppInForeground(true)
        assertFalse(controller.picturePlacement.value.showsPicture)

        engine.reportVideoSizeChanged(1920, 1080)

        // 作废之后要等载体按新几何重新确认，比例到达本身不算画面。
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.presentAsLaidOut(controller)
        assertTrue(controller.picturePlacement.value.showsPicture)
    }

    @Test
    fun `换目标后加载完成补报同尺寸，比例回来才采纳画面`() = runTest {
        val controller = playingController()

        // 换到第二个目标：控制层清空尺寸与比例，屏上铺黑等新帧。
        open(controller, "c.mkv")
        assertNull(controller.videoDisplaySize.value)
        assertNull(controller.picturePlacement.value.aspectRatio)

        // 播放核心预载过这个文件、属性不会再变化：加载完成时按当前尺寸补报一次。
        engine.reportFileLoaded(videoDisplaySize = VideoDisplaySize(1920, 1080))

        assertEquals(1920.0 / 1080.0, controller.videoAspectRatio.value!!, 0.0001)

        // 比例回来之后，载体在新尺寸下确认帧才撤黑。
        engine.presentAsLaidOut(controller)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `切集沿用旧画面，内容信号到达就换比例`() = runTest {
        val controller = playingController()
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.next()

        // 切集期间屏上仍是旧画面：不铺黑。
        assertTrue(controller.picturePlacement.value.showsPicture)

        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        engine.reportFirstFrameReady()

        // 切集路径不变：目标首帧可显示就换成目标比例。
        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)
        assertTrue(controller.picturePlacement.value.showsPicture)
    }

    @Test
    fun `后台切集作废载体已有的帧`() = runTest {
        val controller = playingController()
        controller.setAppInForeground(false)
        val discards = controller.frameDiscards.value

        controller.next()

        // 后台切集不继承屏上旧画面：屏上那一帧作废，黑底等新目标自己的帧。
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.frameDiscards.value > discards)
    }

    @Test
    fun `播放态回前台撤帧作废载体已有的帧`() = runTest {
        val controller = playingController()
        controller.setAppInForeground(false)
        val discards = controller.frameDiscards.value

        controller.setAppInForeground(true)

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.frameDiscards.value > discards)
    }

    @Test
    fun `换目标作废载体已有的帧`() = runTest {
        val controller = playingController()
        val discards = controller.frameDiscards.value

        controller.beginOpenHandover()

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.frameDiscards.value > discards)
    }
}
