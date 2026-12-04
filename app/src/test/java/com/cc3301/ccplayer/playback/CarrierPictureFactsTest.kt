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
    fun `作废后没有钉住的缓冲，帧也不算数`() {
        val facts = facts()

        facts.clearPinned()

        assertNull(facts.pinnedBufferSize)
        assertFalse(facts.presented(1920, 1080))
    }

    @Test
    fun `作废后同一尺寸再推送也要重新钉一次`() {
        val facts = facts()
        facts.clearPinned()

        // 同尺寸重进时控制层不会再发新值：值没变不是拒绝应用的理由，缓冲已经不在钉住状态。
        assertTrue(facts.setVideoDisplaySize(VideoDisplaySize(1920, 1080)))

        facts.markPinned(VideoDisplaySize(1920, 1080))
        // 重新钉住之后还要等当前会话自己的帧。
        assertFalse(facts.presented(1920, 1080))

        facts.markFrame()
        assertTrue(facts.presented(1920, 1080))
    }

    @Test
    fun `已钉住时同一尺寸推送不是新事实`() {
        assertFalse(facts().setVideoDisplaySize(VideoDisplaySize(1920, 1080)))
    }

    @Test
    fun `作废后先到的帧不算画面已就位`() {
        val facts = facts()
        facts.clearPinned()

        facts.markFrame()

        assertFalse(facts.presented(1920, 1080))
    }

    @Test
    fun `视频显示尺寸换了，上一目标的缓冲尺寸不再算钉住`() {
        val facts = facts()

        facts.setVideoDisplaySize(VideoDisplaySize(1280, 720))

        assertFalse(facts.presented(1920, 1080))
    }

    @Test
    fun `视图尺寸与摆放矩形不一致不算已提交`() {
        val facts = facts()

        assertFalse(facts.presented(1600, 900))
    }
}
