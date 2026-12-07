package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面摆放：屏幕上该显示什么、视图矩形与黑底的唯一产出。
 *
 * 黑底是闸：没有可显示画面、还在等屏幕方向、比例未知，三者任一成立就铺，都不成立就撤。
 * 视图矩形只按已提交容器与视频比例算，与播放核心出没出帧无关。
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
        assertTrue(placement(1600f, 900f, 16.0 / 9.0, showsPicture = false).blackLayer)
    }

    @Test
    fun `比例未知时铺黑`() {
        assertTrue(placement(1600f, 900f, null, showsPicture = true).blackLayer)
    }

    @Test
    fun `等屏幕方向期间铺黑`() {
        assertTrue(placement(1600f, 900f, 16.0 / 9.0, showsPicture = true, orientationPending = true).blackLayer)
    }

    @Test
    fun `三个条件都不成立就撤黑`() {
        val covered = placement(1600f, 900f, null, showsPicture = false)
        assertTrue(covered.blackLayer)
        // 比例与画面都到齐、方向不需要等：当即撤黑，不等播放核心按新矩形出帧。
        assertFalse(covered.copy(showsPicture = true, aspectRatio = 16.0 / 9.0).blackLayer)
    }

    @Test
    fun `比例到达让矩形从铺满变内接时直接撤黑`() {
        // 加载中比例未知：视图铺满容器，黑底盖着。
        val covered = placement(1600f, 1000f, null, showsPicture = true)
        assertTrue(covered.blackLayer)
        val measured = covered.copy(aspectRatio = 16.0 / 9.0)
        // 视图换成 16:9 内接矩形，黑底同时撤掉：屏幕上的那一帧本来就是按视频尺寸渲染的。
        assertEquals(900f, measured.viewport.height, TOLERANCE)
        assertEquals(50f, measured.viewport.top, TOLERANCE)
        assertFalse(measured.blackLayer)
    }

    @Test
    fun `视图尺寸等于摆放给出的画面尺寸才算已提交`() {
        val viewport = PictureViewport(left = 10f, top = 0f, width = 1600f, height = 900f)

        assertTrue(pictureViewportCommitted(viewport, viewRectWidth = 1600, viewRectHeight = 900))
        // 尺寸经 dp 换算回像素取整，最多差一个像素。
        assertTrue(pictureViewportCommitted(viewport, viewRectWidth = 1601, viewRectHeight = 899))
    }

    @Test
    fun `视图尺寸与画面尺寸不一致不算已提交`() {
        val viewport = PictureViewport(left = 10f, top = 0f, width = 1600f, height = 900f)

        assertFalse(pictureViewportCommitted(viewport, viewRectWidth = 1602, viewRectHeight = 900))
        assertFalse(pictureViewportCommitted(viewport, viewRectWidth = 1600, viewRectHeight = 902))
    }

    @Test
    fun `容器还没测量的零尺寸矩形不算已提交`() {
        val empty = PictureViewport(left = 0f, top = 0f, width = 0f, height = 0f)

        assertFalse(pictureViewportCommitted(empty, viewRectWidth = 0, viewRectHeight = 0))
    }

    @Test
    fun `还没布局的视图不算已提交`() {
        val viewport = PictureViewport(left = 0f, top = 0f, width = 1600f, height = 900f)

        assertFalse(pictureViewportCommitted(viewport, viewRectWidth = 0, viewRectHeight = 0))
    }

    @Test
    fun `矩形只位移时黑底不变`() {
        val covered = placement(1600f, 1000f, 16.0 / 9.0, showsPicture = true, orientationPending = true)
        assertTrue(covered.blackLayer)
        // 容器变高但画面矩形尺寸不变：只是位置变，黑底仍按同一个条件盖着。
        val shifted = covered.withGeometry(1600f, 1100f)
        assertEquals(50f, covered.viewport.top, TOLERANCE)
        assertEquals(100f, shifted.viewport.top, TOLERANCE)
        assertEquals(900f, shifted.viewport.height, TOLERANCE)
        assertTrue(shifted.blackLayer)
    }

    private fun placement(
        width: Float,
        height: Float,
        ratio: Double?,
        showsPicture: Boolean = false,
        orientationPending: Boolean = false,
    ): PicturePlacement = PicturePlacement(
        containerWidth = width,
        containerHeight = height,
        showsPicture = showsPicture,
        aspectRatio = ratio,
        orientationPending = orientationPending,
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
