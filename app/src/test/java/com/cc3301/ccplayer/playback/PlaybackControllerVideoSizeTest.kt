package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerVideoSizeTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()
    private val dispatcher = UnconfinedTestDispatcher()
    private val controller = PlaybackController(
        engine,
        progress,
        CoroutineScope(dispatcher),
        nowMillis = { dispatcher.scheduler.currentTime },
        classifyPlaybackFailure = { null },
    ).also { engine.attachCarrier(it) }
        .also { it.onPicturePlacementFacts(1600, 900, orientationPending = false) }
        .also { engine.layOut(1600, 900) }

    @Test
    fun `a reported landscape video gives an aspect ratio above one`() {
        open("ep1.mkv")

        engine.reportVideoSizeChanged(1920, 1080)

        assertEquals(1920.0 / 1080.0, controller.videoAspectRatio.value!!, TOLERANCE)
    }

    @Test
    fun `a changed video size updates the aspect ratio`() {
        open("ep1.mkv")
        engine.reportVideoSizeChanged(1920, 1080)

        engine.reportVideoSizeChanged(1080, 1920)

        assertEquals(0.5625, controller.videoAspectRatio.value!!, TOLERANCE)
    }

    @Test
    fun `a non positive size does not overwrite a known aspect ratio`() {
        open("ep1.mkv")
        engine.reportVideoSizeChanged(1920, 1080)

        engine.reportVideoSizeChanged(0, 0)

        assertEquals(1920.0 / 1080.0, controller.videoAspectRatio.value!!, TOLERANCE)
    }

    @Test
    fun `a non positive size before any report leaves the aspect ratio unknown`() {
        open("ep1.mkv")

        engine.reportVideoSizeChanged(0, 1080)

        assertNull(controller.videoAspectRatio.value)
    }

    @Test
    fun `switching media drops the last aspect ratio until the new size arrives`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        controller.next()

        // 切集起点没有目标比例：新目标上报自己的尺寸之前，不拿上一个目标的比例顶替。
        assertNull(controller.videoAspectRatio.value)
    }

    @Test
    fun `the new media ratio waits until the switch finishes`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        engine.reportFramePresented()

        controller.next()
        engine.reportVideoSizeChanged(1080, 1920)

        // 切集沿用屏幕上的旧帧：视频区继续用原片比例，屏上旧画面才不会被拉伸。
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)

        engine.reportMediaLoaded()

        // 首帧已可显示：撤旧帧与换比例在同一次派生里一起生效。
        assertEquals(0.5625, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `a size report after the switch applies normally`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        engine.reportFramePresented()

        controller.next()

        // 切集期间屏上还是原片画面：视频区按原片比例，目标比例到了也不提前换。
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)

        engine.reportVideoSizeChanged(1080, 1920)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)

        engine.reportMediaLoaded()

        // 目标首帧真的上屏：新上报照常生效，不会被永久锁在旧比例。
        assertEquals(0.5625, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `连续切集前移目标后不沿用中间目标的比例`() {
        open("ep1.mkv", "ep2.mkv", "ep3.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        controller.next()
        // 中间目标的比例到了。
        engine.reportVideoSizeChanged(1080, 1920)
        // 连点下一集：目标前移，比例按切集起点同口径清空。
        controller.next()

        assertNull(controller.videoAspectRatio.value)

        // 最终目标的首帧先上屏、尺寸还没上报：不拿中间目标的比例摆矩形。
        engine.reportMediaLoaded()
        assertNull(controller.picturePlacement.value.aspectRatio)
    }

    @Test
    fun `size reports after the session stopped are ignored`() {
        open("ep1.mkv")
        controller.stop()

        engine.reportVideoSizeChanged(1920, 1080)

        assertNull(controller.videoAspectRatio.value)
    }

    @Test
    fun `the reported video display size is published as the viewport fact`() {
        open("ep1.mkv")

        engine.reportVideoSizeChanged(1280, 720)

        assertEquals(VideoDisplaySize(1280, 720), controller.videoDisplaySize.value)
    }

    @Test
    fun `a new target publishes its own display size`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1280, 720)
        engine.reportMediaLoaded()

        controller.next()
        engine.reportVideoSizeChanged(1920, 1080)

        assertEquals(VideoDisplaySize(1920, 1080), controller.videoDisplaySize.value)
    }

    @Test
    fun `the buffer pinned report is forwarded to the engine`() {
        controller.onBufferPinned(VideoDisplaySize(1280, 720))
        // 控制层只转发：没有会话、没有尺寸也照样转给引擎。
        assertEquals(listOf<VideoDisplaySize?>(VideoDisplaySize(1280, 720)), engine.pinnedBufferSizes)
    }

    @Test
    fun `纹理销毁上报空后重建，同一尺寸仍恢复钉住事实`() {
        // 纹理销毁由画面载体上报空；新纹理建好按当前尺寸再报一次，尺寸没变也不省略。
        controller.onBufferPinned(null)
        controller.onBufferPinned(VideoDisplaySize(1280, 720))
        assertEquals(listOf(null, VideoDisplaySize(1280, 720)), engine.pinnedBufferSizes)
    }

    @Test
    fun `stopping the session drops the video display size`() {
        open("ep1.mkv")
        engine.reportVideoSizeChanged(1280, 720)

        controller.stop()

        assertNull(controller.videoDisplaySize.value)
    }

    private fun open(vararg names: String) {
        val files = names.map(::mediaFile)
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
    }

    private fun mediaFile(name: String): MediaFile = MediaFile(name = name, location = "root/$name")

    private companion object {
        const val TOLERANCE = 0.0001
    }
}
