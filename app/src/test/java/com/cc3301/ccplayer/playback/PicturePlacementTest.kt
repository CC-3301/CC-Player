package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面摆放：视图矩形、黑底与几何重绘判据的唯一所有者。
 *
 * 黑底是闸：该铺的条件成立就铺；已经铺着时，撤黑要等视口帧就绪。
 * 几何每次变化都作废视口帧就绪，但不因此把没盖着的画面盖黑。
 */
class PicturePlacementTest {
    @Test
    fun `横容器里的竖屏视频取高度内接并左右居中`() {
        val viewport = placement(1600f, 900f, 9.0 / 16.0).viewport
        assertViewport(546.875f, 0f, 506.25f, 900f, viewport)
    }

    @Test
    fun `竖容器里的横屏视频取宽度内接并上下居中`() {
        val viewport = placement(900f, 1600f, 16.0 / 9.0).viewport
        assertViewport(0f, 546.875f, 900f, 506.25f, viewport)
    }

    @Test
    fun `宽画幅视频取宽度内接并上下居中`() {
        val viewport = placement(1600f, 900f, 2.35).viewport
        assertViewport(0f, 109.5745f, 1600f, 680.8511f, viewport)
    }

    @Test
    fun `比例未知时铺满容器`() {
        assertViewport(0f, 0f, 1600f, 900f, placement(1600f, 900f, null).viewport)
        assertViewport(0f, 0f, 1600f, 900f, placement(1600f, 900f, 0.0).viewport)
        assertViewport(0f, 0f, 1600f, 900f, placement(1600f, 900f, Double.NaN).viewport)
        assertViewport(0f, 0f, 1600f, 900f, placement(1600f, 900f, Double.POSITIVE_INFINITY).viewport)
    }

    @Test
    fun `容器尺寸非正时给出零尺寸矩形`() {
        assertViewport(0f, 0f, 0f, 0f, placement(0f, -100f, 16.0 / 9.0).viewport)
    }

    @Test
    fun `比例判据只认有限正数`() {
        assertFalse(hasKnownVideoAspectRatio(null))
        assertFalse(hasKnownVideoAspectRatio(0.0))
        assertFalse(hasKnownVideoAspectRatio(-0.5))
        assertFalse(hasKnownVideoAspectRatio(Double.NaN))
        assertFalse(hasKnownVideoAspectRatio(Double.POSITIVE_INFINITY))
        assertFalse(hasKnownVideoAspectRatio(Double.NEGATIVE_INFINITY))
        assertTrue(hasKnownVideoAspectRatio(0.5625))
        assertTrue(hasKnownVideoAspectRatio(16.0 / 9.0))
    }

    @Test
    fun `没有可显示画面时铺黑`() {
        val placement = placement(1600f, 900f, 16.0 / 9.0)
            .withFacts(videoAspectRatio = 16.0 / 9.0, showsPicture = false, orientationPending = false)
        assertTrue(placement.blackLayer)
    }

    @Test
    fun `比例未知时铺黑`() {
        val placement = placement(1600f, 900f, null)
            .withFacts(videoAspectRatio = null, showsPicture = true, orientationPending = false)
        assertTrue(placement.blackLayer)
    }

    @Test
    fun `等屏幕方向期间铺黑`() {
        val placement = placement(1600f, 900f, 16.0 / 9.0)
            .withFacts(videoAspectRatio = 16.0 / 9.0, showsPicture = true, orientationPending = true)
        assertTrue(placement.blackLayer)
    }

    @Test
    fun `比例到达而视口帧未就绪时继续铺黑，出过一帧才撤`() {
        // 进页：屏上没有画面，铺黑。
        val entry = placement(1600f, 900f, null)
            .withFacts(videoAspectRatio = null, showsPicture = false, orientationPending = false)
        assertTrue(entry.blackLayer)
        // 比例到达：视图换成内接矩形，但播放核心还没按这个矩形出过帧，黑底不能撤。
        val measured = entry.withFacts(
            videoAspectRatio = 16.0 / 9.0,
            showsPicture = true,
            orientationPending = false,
        )
        assertTrue(measured.blackLayer)
        // 播放核心按该几何出过一帧：撤黑。
        assertFalse(measured.withViewportFrame().blackLayer)
    }

    @Test
    fun `几何变化作废视口帧就绪，盖着的黑底不撤`() {
        // 进页黑底还盖着：比例到达、画面也有了，但播放核心没按这个矩形出过帧。
        val covered = PicturePlacement()
            .withGeometry(1600f, 900f)
            .withFacts(videoAspectRatio = null, showsPicture = false, orientationPending = false)
        val measured = covered.withFacts(
            videoAspectRatio = 16.0 / 9.0,
            showsPicture = true,
            orientationPending = false,
        )
        assertTrue(measured.blackLayer)
        // 转屏：几何重新提交，视口帧就绪再次作废，黑底继续盖着。
        val resized = measured.withGeometry(900f, 1600f)
        assertEquals(900f, resized.containerWidth, TOLERANCE)
        assertTrue(resized.blackLayer)
        assertFalse(resized.withViewportFrame().blackLayer)
    }

    @Test
    fun `几何变化不把没盖着的画面盖黑`() {
        val uncovered = placement(1600f, 900f, 16.0 / 9.0)
            .withFacts(videoAspectRatio = 16.0 / 9.0, showsPicture = true, orientationPending = false)
            .withViewportFrame()
        // 转屏：几何作废视口帧就绪，但此前没有黑底，转屏过程中不黑屏。
        assertFalse(uncovered.withGeometry(900f, 1600f).blackLayer)
    }

    @Test
    fun `比例到达让矩形从铺满变内接时作废视口帧就绪`() {
        // 加载中比例未知：视图铺满容器，播放核心已经按这个矩形出过帧。
        val playingFullBleed = PicturePlacement()
            .withGeometry(1600f, 1000f)
            .withFacts(videoAspectRatio = null, showsPicture = true, orientationPending = false)
            .withViewportFrame()
        // 比例到达：视图从铺满换成 16:9 内接矩形，矩形变了，就绪随之作废。
        val measured = playingFullBleed.withFacts(
            videoAspectRatio = 16.0 / 9.0,
            showsPicture = true,
            orientationPending = false,
        )
        assertTrue(measured.blackLayer)
        assertEquals(900f, measured.viewport.height, TOLERANCE)
        assertEquals(50f, measured.viewport.top, TOLERANCE)
        // 按新矩形出过一帧才撤。
        assertFalse(measured.withViewportFrame().blackLayer)
    }

    @Test
    fun `画面矩形只位移不作废视口帧就绪`() {
        // 16:9 的画面在 1600x1000 的容器里是 1600x900，上下各留 50；黑底盖着等屏幕方向。
        val covered = PicturePlacement()
            .withGeometry(1600f, 1000f)
            .withFacts(videoAspectRatio = 16.0 / 9.0, showsPicture = true, orientationPending = true)
            .withViewportFrame()
        assertTrue(covered.blackLayer)
        // 容器变高但画面矩形尺寸不变：只是上下留白变多，缓冲仍然有效。
        val shifted = covered.withGeometry(1600f, 1100f)
        assertEquals(50f, covered.viewport.top, TOLERANCE)
        assertEquals(100f, shifted.viewport.top, TOLERANCE)
        assertEquals(900f, shifted.viewport.height, TOLERANCE)
        assertTrue(shifted.viewportFrameReady)
        // 方向等到了：按已有就绪撤黑，不需要再出一帧。
        assertFalse(
            shifted.withFacts(
                videoAspectRatio = 16.0 / 9.0,
                showsPicture = true,
                orientationPending = false,
            ).blackLayer,
        )
    }

    @Test
    fun `矩形没变的重复提交不作废视口帧就绪`() {
        val ready = PicturePlacement()
            .withGeometry(1600f, 900f)
            .withFacts(videoAspectRatio = 16.0 / 9.0, showsPicture = true, orientationPending = false)
            .withViewportFrame()
        assertFalse(ready.blackLayer)
        // 同一容器尺寸、同一比例：矩形没变，就绪保留。
        assertFalse(ready.withGeometry(1600f, 900f).blackLayer)
        assertFalse(
            ready.withFacts(
                videoAspectRatio = 16.0 / 9.0,
                showsPicture = true,
                orientationPending = false,
            ).blackLayer,
        )
    }

    private fun placement(width: Float, height: Float, ratio: Double?): PicturePlacement =
        PicturePlacement().withGeometry(width, height).withFacts(
            videoAspectRatio = ratio,
            showsPicture = false,
            orientationPending = false,
        )

    private fun assertViewport(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        viewport: PictureViewport,
    ) {
        assertEquals(left, viewport.left, TOLERANCE)
        assertEquals(top, viewport.top, TOLERANCE)
        assertEquals(width, viewport.width, TOLERANCE)
        assertEquals(height, viewport.height, TOLERANCE)
    }

    private companion object {
        const val TOLERANCE = 0.001f
    }
}
