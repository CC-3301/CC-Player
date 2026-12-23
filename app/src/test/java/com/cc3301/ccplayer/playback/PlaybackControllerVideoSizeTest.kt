package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `切集沿用旧画面期间矩形按原片比例摆放`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        engine.reportFramePresented()

        controller.next()
        engine.reportVideoSizeChanged(1080, 1920)

        // 切集沿用旧画面：目标尺寸到了也仍按原片比例摆放，等内容信号再换。
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)
        assertTrue(controller.picturePlacement.value.showsPicture)
    }

    @Test
    fun `切集沿用旧画面，内容信号到达才换目标比例`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        engine.reportFramePresented()

        controller.next()

        // 切集起点沿用旧画面：矩形继续按原片比例摆放。
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)

        engine.reportVideoSizeChanged(1080, 1920)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, TOLERANCE)

        engine.reportMediaLoaded()
        engine.reportFirstFrameReady()

        // 目标首帧可显示：内容信号把屏上画面与比例一起换成目标。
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
    fun `关闭视频轨时的尺寸上报不改变视频比例`() {
        open("ep1.mkv")
        engine.reportVideoSizeChanged(2160, 3840)
        controller.setVideoTrackEnabled(false)
        engine.reportVideoSizeChanged(960, 540)
        assertEquals(0.5625, controller.videoAspectRatio.value!!, TOLERANCE)
        controller.setVideoTrackEnabled(true)
        engine.reportVideoSizeChanged(2160, 3840)
        assertEquals(0.5625, controller.videoAspectRatio.value!!, TOLERANCE)
    }

    @Test
    fun `size reports after the session stopped are ignored`() {
        open("ep1.mkv")
        controller.stop()

        engine.reportVideoSizeChanged(1920, 1080)

        assertNull(controller.videoAspectRatio.value)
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
