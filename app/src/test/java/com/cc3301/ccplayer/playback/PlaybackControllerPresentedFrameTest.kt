package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
    fun `没有重设几何时，比例一到就采纳已确认的帧`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        engine.reportMediaLoaded()

        // 帧先到、比例还没到：先不采纳。
        engine.presentAsLaidOut(controller)
        assertFalse(controller.picturePlacement.value.showsPicture)

        engine.reportVideoSizeChanged(1920, 1080)

        // 本目标没有重设几何（比例与已下发几何相同）：不等下一帧，比例到达即采纳。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `前台切集沿用屏上旧画面，不铺黑`() = runTest {
        val controller = playingController()
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.next()

        // 前台切集沿用上一条视频的画面与比例，直到目标帧接管。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)
    }

    @Test
    fun `同比例换目标不重设几何，新帧到了就撤黑`() = runTest {
        val controller = playingController()
        engine.presentAsLaidOut(controller)
        assertTrue(controller.picturePlacement.value.showsPicture)
        // 切到同比例（16:9）不同分辨率的下一集。
        controller.next()
        engine.reportMediaLoaded()
        val discards = controller.frameDiscards.value
        // 播放核心判比例相同、不重设几何：不发几何设定通知，只报尺寸。
        engine.reportVideoReconfigured(1280, 720, geometrySet = false)
        assertEquals(discards, controller.frameDiscards.value)
        engine.presentAsLaidOut(controller)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
        assertEquals(1280.0 / 720.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)
    }
    @Test
    fun `切集沿用旧画面时，残留缓冲上屏不顶替旧画面`() = runTest {
        val controller = playingController()

        controller.next()
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        // 上一条视频残留的缓冲此刻上屏：不算本次加载的帧，旧画面仍按原片比例留在屏上。
        engine.presentAsLaidOut(controller)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)

        // 目标首帧可显示之后才换成目标比例。
        engine.reportFirstFrameReady()
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)
    }

    @Test
    fun `视口重设作废重设之前到达的帧`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        engine.reportMediaLoaded()

        // 首帧按窗口默认几何先到：比例还没到，先记下。
        engine.presentAsLaidOut(controller)
        val discards = controller.frameDiscards.value
        assertFalse(controller.picturePlacement.value.showsPicture)

        // 播放核心写入视口：重设之前那一帧不再算撤黑判据，黑底状态不变。
        controller.onViewportGeometrySet(engine.currentLoadToken)
        assertTrue(controller.frameDiscards.value > discards)
        assertTrue(controller.picturePlacement.value.blackLayer)

        // 比例到达也不采纳重设之前那一帧。
        engine.reportVideoSizeChanged(1920, 1080)
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)

        // 几何设定之后到达的帧才让「画面已就位」成立。
        engine.presentAsLaidOut(controller)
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
    fun `换目标后尺寸到达，载体确认帧才撤黑`() = runTest {
        val controller = playingController()

        // 换到第二个目标：控制层清空比例，屏上铺黑等新帧。
        open(controller, "c.mkv")
        assertNull(controller.picturePlacement.value.aspectRatio)

        // 视频输出重配后读到新目标的尺寸：比例回来，但屏上还没有帧。
        engine.reportVideoSizeChanged(1920, 1080)

        assertEquals(1920.0 / 1080.0, controller.videoAspectRatio.value!!, 0.0001)
        assertFalse(controller.picturePlacement.value.showsPicture)

        engine.reportFileLoaded()
        // 本次加载确认会出画面之后到达的帧才算归属本次加载。
        engine.reportFirstFrameReady()
        engine.presentAsLaidOut(controller)

        // 载体确认帧之后才撤黑。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `切集沿用旧画面，内容信号到达就换比例`() = runTest {
        val controller = playingController()
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.next()

        // 切集期间屏上仍是旧画面：不铺黑，比例还是原片的。
        assertTrue(controller.picturePlacement.value.showsPicture)
        engine.reportFileLoaded()
        engine.reportVideoSizeChanged(1080, 1920)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)

        engine.reportFirstFrameReady()

        // 目标首帧可显示就换成目标比例。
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

    @Test
    fun `暂停态切集唯一一帧早于确认到达也撤黑，不按无帧失败回退原片`() = runTest {
        val controller = playingController()
        val failures = collectFailures(controller)

        controller.next()
        engine.reportFileLoaded()
        controller.pause()

        // 目标只有这一帧，它在引擎重配之前上屏：确认到达之前屏上仍是旧画面。
        engine.presentAsLaidOut(controller)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)

        // 引擎随后重配并确认本次加载会出画面；暂停态之后不再有第二帧。
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportVideoReconfigured()

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)

        advanceTimeBy(PlaybackController.NO_FRAME_WINDOW_MILLIS * 2)
        runCurrent()

        // 目标确实出了帧：等新帧窗口不能把它判成无帧失败。
        assertTrue(failures.isEmpty())
        assertEquals(1, controller.currentIndex.value)
        assertFalse(controller.restoring.value)
    }

    private fun TestScope.collectFailures(controller: PlaybackController): List<PlaybackFailure> {
        val failures = mutableListOf<PlaybackFailure>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.playbackFailures.collect { failures += it }
        }
        return failures
    }
}
