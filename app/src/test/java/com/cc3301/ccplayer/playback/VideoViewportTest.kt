package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放核心视口：视频显示尺寸成对发布，读取方只读一个不可变引用。 */
class VideoViewportTest {

    private val viewport = VideoViewport()

    @Test
    fun `只有一个分量到达时不发布视口`() {
        assertNull(viewport.onDisplayWidth(1280))
        assertNull(viewport.size)
    }

    @Test
    fun `两个分量到齐时成对发布并给出要下发的尺寸`() {
        viewport.onDisplayWidth(1280)

        assertEquals(VideoDisplaySize(1280, 720), viewport.onDisplayHeight(720))
        assertEquals(VideoDisplaySize(1280, 720), viewport.size)
    }

    @Test
    fun `同一尺寸重复到达不再给出要下发的尺寸`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        assertNull(viewport.onDisplayWidth(1280))
        assertNull(viewport.onDisplayHeight(720))
        assertEquals(VideoDisplaySize(1280, 720), viewport.size)
    }

    @Test
    fun `两个分量都换成新尺寸后发布新视口`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        viewport.onDisplayWidth(1920)
        assertEquals(VideoDisplaySize(1920, 1080), viewport.onDisplayHeight(1080))
        assertEquals(VideoDisplaySize(1920, 1080), viewport.size)
    }

    @Test
    fun `非正分量不发布视口`() {
        viewport.onDisplayWidth(1280)

        assertNull(viewport.onDisplayHeight(0))
        assertNull(viewport.size)
    }

    @Test
    fun `视口未知时缓冲钉住回报不允许下发`() {
        assertFalse(viewport.isPinnedAt(VideoDisplaySize(1280, 720)))
    }

    @Test
    fun `视口已发布但未回报钉住尺寸时不允许下发`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        assertFalse(viewport.isPinnedAt(null))
    }

    @Test
    fun `钉住尺寸与视口不一致时不允许下发`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        assertFalse(viewport.isPinnedAt(VideoDisplaySize(1920, 1080)))
    }

    @Test
    fun `钉住尺寸与视口一致时允许下发`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        assertTrue(viewport.isPinnedAt(VideoDisplaySize(1280, 720)))
    }

    @Test
    fun `缓存尺寸与帧尺寸一致时归还补报尺寸`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        assertEquals(VideoDisplaySize(1280, 720), viewport.sizeMatchingFrame(1280, 720, 1.0))
    }

    @Test
    fun `宽高互换也算一致：旋转片源的帧尺寸与显示尺寸互换`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        assertEquals(VideoDisplaySize(1280, 720), viewport.sizeMatchingFrame(720, 1280, 1.0))
    }

    @Test
    fun `帧尺寸读不到时不归还补报尺寸`() {
        viewport.onDisplayWidth(1280)
        viewport.onDisplayHeight(720)

        assertNull(viewport.sizeMatchingFrame(0, 0, 1.0))
        assertNull(viewport.sizeMatchingFrame(null, null, 1.0))
    }

    @Test
    fun `帧尺寸对不上时不归还补报尺寸，后续上报照常发布`() {
        viewport.onDisplayWidth(960)
        viewport.onDisplayHeight(540)

        assertNull(viewport.sizeMatchingFrame(1280, 720, 1.0))

        viewport.onDisplayWidth(1280)
        assertEquals(VideoDisplaySize(1280, 720), viewport.onDisplayHeight(720))
    }

    @Test
    fun `像素宽高比把帧宽换算成显示宽后才比对`() {
        viewport.onDisplayWidth(1920)
        viewport.onDisplayHeight(1080)

        assertEquals(VideoDisplaySize(1920, 1080), viewport.sizeMatchingFrame(1440, 1080, 4.0 / 3.0))
    }

    @Test
    fun `像素宽高比大于 1 时换算宽并截断取整`() {
        viewport.onDisplayWidth(872)
        viewport.onDisplayHeight(480)

        assertEquals(VideoDisplaySize(872, 480), viewport.sizeMatchingFrame(720, 480, 40.0 / 33.0))
    }

    @Test
    fun `像素宽高比小于 1 时换算高并截断取整`() {
        viewport.onDisplayWidth(720)
        viewport.onDisplayHeight(540)

        assertEquals(VideoDisplaySize(720, 540), viewport.sizeMatchingFrame(720, 480, 8.0 / 9.0))
    }

    @Test
    fun `像素宽高比读不到时直接归还缓存尺寸`() {
        viewport.onDisplayWidth(960)
        viewport.onDisplayHeight(540)

        assertEquals(VideoDisplaySize(960, 540), viewport.sizeMatchingFrame(1440, 1080, null))
        assertEquals(VideoDisplaySize(960, 540), viewport.sizeMatchingFrame(1440, 1080, 0.0))
    }

    @Test
    fun `缓存尺寸为空时不归还补报尺寸`() {
        assertNull(viewport.sizeMatchingFrame(1280, 720, 1.0))
    }

    private companion object {
        const val TOLERANCE = 0.0001
    }
}
