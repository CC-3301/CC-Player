package com.cc3301.ccplayer.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 画面载体自己持有的画面事实：换目标时与上一目标有关的缓冲钉住与帧一并作废。 */
class CarrierPictureFactsTest {

    private fun facts(): CarrierPictureFacts = CarrierPictureFacts().apply {
        setVideoDisplaySize(VideoDisplaySize(1920, 1080))
        setViewport(PictureViewport(left = 0f, top = 0f, width = 1920f, height = 1080f))
        markPinned(VideoDisplaySize(1920, 1080))
        markFrame()
    }

    @Test
    fun `钉住之后的帧才算画面已就位`() {
        assertTrue(facts().presented(1920, 1080))
    }

    @Test
    fun `换目标作废缓冲钉住与帧`() {
        val facts = facts()

        facts.discard()

        assertNull(facts.pinnedBufferSize)
        assertFalse(facts.presented(1920, 1080))
    }

    @Test
    fun `作废后重新钉住仍要等新目标自己的帧`() {
        val facts = facts()

        facts.discard()
        facts.markPinned(VideoDisplaySize(1920, 1080))

        // 上一目标那一帧不算数：重新钉住之后还要等下一帧。
        assertFalse(facts.presented(1920, 1080))

        facts.markFrame()
        assertTrue(facts.presented(1920, 1080))
    }

    @Test
    fun `视频显示尺寸换了，上一目标的缓冲尺寸不再算钉住`() {
        val facts = facts()

        facts.setVideoDisplaySize(VideoDisplaySize(1280, 720))

        assertFalse(facts.presented(1920, 1080))
    }

    @Test
    fun `纹理销毁后没有钉住的缓冲也没有帧`() {
        val facts = facts()

        facts.clearPinned()

        assertNull(facts.pinnedBufferSize)
        assertFalse(facts.presented(1920, 1080))
    }

    @Test
    fun `视图尺寸与摆放矩形不一致不算已提交`() {
        val facts = facts()

        assertFalse(facts.presented(1600, 900))
    }
}
