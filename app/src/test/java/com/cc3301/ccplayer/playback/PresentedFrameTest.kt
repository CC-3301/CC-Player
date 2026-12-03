package com.cc3301.ccplayer.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「画面已就位」：撤黑的唯一判据，三条事实都由画面载体产出。 */
class PresentedFrameTest {

    @Test
    fun `三条事实同时成立才算画面已就位`() {
        val ready = PresentedFrame(
            viewportCommitted = true,
            bufferPinned = true,
            frameAfterPin = true,
        )

        assertTrue(ready.presented)
    }

    @Test
    fun `缺任何一条都不是画面已就位`() {
        val 缺帧 = PresentedFrame(viewportCommitted = true, bufferPinned = true, frameAfterPin = false)
        val 缺钉住 = PresentedFrame(viewportCommitted = true, bufferPinned = false, frameAfterPin = true)
        val 缺矩形 = PresentedFrame(viewportCommitted = false, bufferPinned = true, frameAfterPin = true)

        assertFalse(缺帧.presented)
        assertFalse(缺钉住.presented)
        assertFalse(缺矩形.presented)
    }

    @Test
    fun `视图尺寸等于摆放给出的画面尺寸才算已提交`() {
        val viewport = PictureViewport(left = 10f, top = 0f, width = 1600f, height = 900f)

        assertTrue(pictureViewportCommitted(viewport, laidOutWidth = 1600, laidOutHeight = 900))
        // 尺寸经 dp 换算回像素取整，最多差一个像素。
        assertTrue(pictureViewportCommitted(viewport, laidOutWidth = 1601, laidOutHeight = 899))
    }

    @Test
    fun `视图尺寸与画面尺寸不一致不算已提交`() {
        val viewport = PictureViewport(left = 10f, top = 0f, width = 1600f, height = 900f)

        assertFalse(pictureViewportCommitted(viewport, laidOutWidth = 1602, laidOutHeight = 900))
        assertFalse(pictureViewportCommitted(viewport, laidOutWidth = 1600, laidOutHeight = 902))
    }

    @Test
    fun `容器还没测量的零尺寸矩形不算已提交`() {
        val empty = PictureViewport(left = 0f, top = 0f, width = 0f, height = 0f)

        assertFalse(pictureViewportCommitted(empty, laidOutWidth = 0, laidOutHeight = 0))
    }

    @Test
    fun `还没布局的视图不算已提交`() {
        val viewport = PictureViewport(left = 0f, top = 0f, width = 1600f, height = 900f)

        assertFalse(pictureViewportCommitted(viewport, laidOutWidth = 0, laidOutHeight = 0))
    }
}
