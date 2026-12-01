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
    )

    @Test
    fun `no reported video size leaves the aspect ratio unknown`() {
        open("ep1.mkv")

        assertNull(controller.videoAspectRatio.value)
    }

    @Test
    fun `a reported landscape video gives an aspect ratio above one`() {
        open("ep1.mkv")

        engine.reportVideoSizeChanged(1920, 1080)

        assertEquals(1920.0 / 1080.0, controller.videoAspectRatio.value!!, TOLERANCE)
    }

    @Test
    fun `a reported portrait video gives an aspect ratio below one`() {
        open("ep1.mkv")

        engine.reportVideoSizeChanged(1080, 1920)

        assertEquals(1080.0 / 1920.0, controller.videoAspectRatio.value!!, TOLERANCE)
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
    fun `switching media keeps the last aspect ratio until the new size arrives`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        controller.next()

        assertEquals(1920.0 / 1080.0, controller.videoAspectRatio.value!!, TOLERANCE)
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
        assertEquals(1920.0 / 1080.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)

        engine.reportMediaLoaded()

        // 首帧已可显示：撤旧帧与换比例在同一次派生里一起生效。
        assertEquals(0.5625, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `a size report after the switch applies normally`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        engine.reportFramePresented()

        controller.next()
        engine.reportMediaLoaded()

        // 切集期间引擎一次比例都没上报：视频区沿用上一个已知比例。
        assertEquals(1920.0 / 1080.0, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)

        engine.reportVideoSizeChanged(1080, 1920)

        // 切集结束后新上报照常生效，不会被永久锁在旧比例。
        assertEquals(0.5625, controller.surfacePresentation.value.aspectRatio!!, TOLERANCE)
    }

    @Test
    fun `stopping the session drops the aspect ratio`() {
        open("ep1.mkv")
        engine.reportVideoSizeChanged(1920, 1080)

        controller.stop()

        assertNull(controller.videoAspectRatio.value)
    }

    @Test
    fun `size reports after the session stopped are ignored`() {
        open("ep1.mkv")
        controller.stop()

        engine.reportVideoSizeChanged(1920, 1080)

        assertNull(controller.videoAspectRatio.value)
    }

    @Test
    fun `the reported video display size becomes the playback core viewport`() {
        open("ep1.mkv")

        engine.reportVideoSizeChanged(1280, 720)

        assertEquals(listOf(1280 to 720), engine.surfaceSizes)
    }

    @Test
    fun `a new target reports its own display size and the viewport follows`() {
        open("ep1.mkv", "ep2.mkv")
        engine.reportVideoSizeChanged(1280, 720)
        engine.reportMediaLoaded()

        controller.next()
        engine.reportVideoSizeChanged(1920, 1080)

        assertEquals(listOf(1280 to 720, 1920 to 1080), engine.surfaceSizes)
    }

    @Test
    fun `the same display size reported again does not rewrite the viewport`() {
        open("ep1.mkv")

        engine.reportVideoSizeChanged(1280, 720)
        engine.reportVideoSizeChanged(1280, 720)

        assertEquals(listOf(1280 to 720), engine.surfaceSizes)
    }

    @Test
    fun `container resizes do not touch the playback core viewport`() {
        open("ep1.mkv")
        engine.reportVideoSizeChanged(1280, 720)

        controller.onPictureContainerResized(1600, 2560)
        controller.onPictureContainerResized(2560, 1600)

        assertEquals(listOf(1280 to 720), engine.surfaceSizes)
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
