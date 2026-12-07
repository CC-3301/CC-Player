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
 * 比例首次到达会重排画面视图矩形，屏上那一帧按旧矩形渲染，显示在新矩形上会被拉伸（ADR-0058）。
 * 屏上是当前加载自己的画面时撤帧铺黑，等按新矩形上屏的帧再撤黑；
 * 切集沿用屏幕末帧、矩形不变与屏上本来没有画面三条路径不撤帧。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerFirstAspectTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    private fun TestScope.controller(): PlaybackController = PlaybackController(
        engine,
        progress,
        CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        nowMillis = { testScheduler.currentTime },
        classifyPlaybackFailure = { null },
    )

    private fun TestScope.open(
        controller: PlaybackController,
        containerWidth: Int = 1600,
        containerHeight: Int = 900,
        vararg names: String,
    ) {
        val files = names.map { MediaFile(name = it, location = "root/$it") }
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        // 16:9 视频在容器里的内接矩形是 1600×900，视图按它布局。
        controller.onPicturePlacementFacts(containerWidth, containerHeight, orientationPending = false)
        engine.layOut(1600, 900)
    }

    /** 起播第一集：屏上是当前加载自己的画面，比例 16:9。 */
    private fun TestScope.playingController(
        containerWidth: Int = 1600,
        containerHeight: Int = 900,
    ): PlaybackController {
        val controller = controller()
        engine.attachCarrier(controller)
        open(controller, containerWidth, containerHeight, "a.mkv", "b.mkv")
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        return controller
    }

    @Test
    fun `屏上是当前加载自己的画面且矩形要重排时比例首次到达撤帧铺黑，新帧上屏再撤黑`() = runTest {
        // 竖屏容器：比例未知时视图矩形铺满 1600×2560，比例到达后缩成 1600×900。
        val controller = playingController(containerWidth = 1600, containerHeight = 2560)
        controller.next()
        // 目标首帧先于尺寸到达：屏上已是当前加载自己的画面，比例仍未知。
        engine.reportMediaLoaded()
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertNull(controller.videoAspectRatio.value)

        engine.reportVideoSizeChanged(1920, 1080)

        // 那一帧按铺满容器的旧矩形渲染：撤掉它铺黑，等按内接矩形上屏的帧。
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)

        engine.presentAsLaidOut(controller)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `矩形不变时比例首次到达不撤帧`() = runTest {
        // 容器就是 16:9：比例到达前后视图矩形都是 1600×900，没有拉伸可言。
        val controller = playingController()
        controller.next()
        engine.reportMediaLoaded()
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertNull(controller.videoAspectRatio.value)

        engine.reportVideoSizeChanged(1280, 720)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `切集沿用屏幕末帧时目标比例到达不撤帧`() = runTest {
        val controller = playingController(containerWidth = 1600, containerHeight = 2560)
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.next()
        assertTrue(controller.picturePlacement.value.showsPicture)

        // 切集起点没有目标比例：目标尺寸到达时屏上仍是旧画面，不铺黑。
        engine.reportVideoSizeChanged(1080, 1920)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `同一目标比例再变化不撤帧`() = runTest {
        val controller = playingController()
        assertTrue(controller.picturePlacement.value.showsPicture)

        engine.reportVideoSizeChanged(1080, 1920)

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.picturePlacement.value.blackLayer)
    }

    @Test
    fun `屏上没有画面时比例首次到达不额外撤帧`() = runTest {
        val controller = controller()
        engine.attachCarrier(controller)
        open(controller, containerWidth = 1600, containerHeight = 2560, "a.mkv")
        val discards = controller.frameDiscards.value

        engine.reportVideoSizeChanged(1920, 1080)

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.picturePlacement.value.blackLayer)
        // 屏上本来就没有帧：不产生一次作废。
        assertEquals(discards, controller.frameDiscards.value)
    }
}
