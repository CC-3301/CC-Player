package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 画面载体自己持有的画面事实：尺寸与帧都归属当前会话，缓冲只在屏上没有画面且尺寸真变时重设。 */
class CarrierPictureFactsTest {

    private fun facts(): CarrierPictureFacts = CarrierPictureFacts().apply {
        setVideoDisplaySize(VideoDisplaySize(1920, 1080))
        markPinned(VideoDisplaySize(1920, 1080))
        markFrame()
    }

    @Test
    fun `钉住之后的帧才算画面已就位`() {
        assertTrue(facts().presented)
    }

    @Test
    fun `已钉住时同一尺寸推送不是新事实`() {
        assertFalse(facts().setVideoDisplaySize(VideoDisplaySize(1920, 1080)))
    }

    @Test
    fun `视频显示尺寸真变才重新钉住`() {
        val facts = facts()
        facts.discardFrame()

        assertTrue(facts.setVideoDisplaySize(VideoDisplaySize(1280, 720)))
        facts.markPinned(VideoDisplaySize(1280, 720))

        // 换到新尺寸是一次新的钉住：帧要在这个尺寸下重新来过。
        assertFalse(facts.presented)

        facts.markFrame()
        assertTrue(facts.presented)
    }

    @Test
    fun `重新钉住时同一帧作废`() {
        val facts = facts()

        // 纹理重建后按同一尺寸重新钉住：上一帧不是这次钉住之后的帧。
        facts.markPinned(VideoDisplaySize(1920, 1080))

        assertFalse(facts.presented)

        facts.markFrame()
        assertTrue(facts.presented)
    }

    @Test
    fun `换目标只作废帧，缓冲钉住保持`() {
        val facts = facts()

        facts.discardFrame()

        // 缓冲还钉在原尺寸上：换目标不重新分配纹理缓冲。
        assertEquals(VideoDisplaySize(1920, 1080), facts.pinnedBufferSize)
        assertFalse(facts.presented)
    }

    @Test
    fun `换目标后本会话尺寸未到不算已就位`() {
        val facts = facts()
        facts.discardFrame()

        // 新目标的第一帧先到、尺寸还没到：不拿上一个目标的尺寸顶替。
        facts.markFrame()

        assertFalse(facts.presented)
    }

    @Test
    fun `换目标后同尺寸到达不重设缓冲但算已就位`() {
        val facts = facts()
        facts.discardFrame()
        facts.markFrame()

        // 同尺寸到达不是新事实：缓冲不重设。
        assertFalse(facts.setVideoDisplaySize(VideoDisplaySize(1920, 1080)))
        assertEquals(VideoDisplaySize(1920, 1080), facts.pinnedBufferSize)

        assertTrue(facts.presented)
    }

    @Test
    fun `视频显示尺寸换了，上一目标的缓冲尺寸不再算钉住`() {
        val facts = facts()

        facts.setVideoDisplaySize(VideoDisplaySize(1280, 720))

        assertFalse(facts.presented)
    }

    @Test
    fun `屏上已有画面时尺寸上报只记录不重设缓冲`() {
        val facts = facts()

        // 上一部片的尺寸在可见期间迟到：正在出帧，重设就是把缓冲重新分配一次。
        assertFalse(facts.setVideoDisplaySize(VideoDisplaySize(1280, 720)))

        assertEquals(VideoDisplaySize(1920, 1080), facts.pinnedBufferSize)
        assertEquals(VideoDisplaySize(1280, 720), facts.videoDisplaySize)
    }

    @Test
    fun `切到不同尺寸的目标时缓冲在采纳之前重设`() {
        val facts = facts()

        // 屏上还沿用旧帧，新目标的尺寸到达：只记录，缓冲仍钉在上一集的尺寸上。
        facts.setVideoDisplaySize(VideoDisplaySize(1280, 720))

        // 不一致就得在采纳之前重设一次，否则新目标的帧整集按上一集的几何渲染。
        assertTrue(facts.bufferNeedsRepin)
        assertFalse(facts.presented)

        // 重设作废这一帧：下一帧才可能在新的缓冲尺寸上成立。
        facts.markPinned(VideoDisplaySize(1280, 720))
        assertFalse(facts.bufferNeedsRepin)
        assertFalse(facts.presented)

        facts.markFrame()
        assertTrue(facts.presented)
    }

    @Test
    fun `屏上没有画面时迟到的尺寸在下一个目标上补钉一次`() {
        val facts = facts()

        // 屏上正在出帧：只记录，缓冲还钉在旧尺寸上。
        facts.setVideoDisplaySize(VideoDisplaySize(1280, 720))
        // 换目标：屏上已没有画面，重设安全。
        facts.discardFrame()

        // 新目标报告的尺寸与记录的一致，缓冲却还钉在旧尺寸上：这一次补钉。
        assertTrue(facts.setVideoDisplaySize(VideoDisplaySize(1280, 720)))
    }

    @Test
    fun `纹理销毁后缓冲钉住与帧一起作废`() {
        val facts = facts()

        facts.textureReplaced()

        assertNull(facts.pinnedBufferSize)
        assertFalse(facts.presented)
    }
}
