package com.cc3301.ccplayer.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 画面载体自己的帧事实：纹理换新或作废之后，要等下一帧才算有帧。 */
class CarrierPictureFactsTest {

    private val facts = CarrierPictureFacts()

    @Test
    fun `还没收到帧时不算有帧`() {
        assertFalse(facts.hasFrame)
    }

    @Test
    fun `纹理收到帧后算有帧`() {
        facts.markFrame()

        assertTrue(facts.hasFrame)
    }

    @Test
    fun `作废帧之后要等下一帧`() {
        facts.markFrame()

        facts.discardFrame()

        assertFalse(facts.hasFrame)
    }

    @Test
    fun `纹理换新之后要等下一帧`() {
        facts.markFrame()

        facts.textureReplaced()

        assertFalse(facts.hasFrame)
    }
}
