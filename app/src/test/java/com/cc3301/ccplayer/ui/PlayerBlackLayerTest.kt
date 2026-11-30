package com.cc3301.ccplayer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 黑底层只由控制层派生的画面判据与屏幕方向等待决定：
 * 没有可显示的画面、屏上那一帧的比例还不知道、或还在等屏幕方向，就铺黑底。
 */
class PlayerBlackLayerTest {

    @Test
    fun `a visible picture with a known ratio keeps the black layer off`() {
        assertFalse(
            showPlayerBlackLayer(
                showsPicture = true,
                videoAspectRatio = 0.5625,
                orientationPending = false,
            ),
        )
    }

    @Test
    fun `no picture on the surface draws the black layer`() {
        assertTrue(
            showPlayerBlackLayer(
                showsPicture = false,
                videoAspectRatio = 16.0 / 9.0,
                orientationPending = false,
            ),
        )
    }

    @Test
    fun `an unknown ratio covers the picture before the first placement`() {
        assertTrue(
            showPlayerBlackLayer(
                showsPicture = true,
                videoAspectRatio = null,
                orientationPending = false,
            ),
        )
    }

    @Test
    fun `the cover leaves with the first placement`() {
        val before = showPlayerBlackLayer(
            showsPicture = true,
            videoAspectRatio = null,
            orientationPending = false,
        )
        val after = showPlayerBlackLayer(
            showsPicture = true,
            videoAspectRatio = 0.5625,
            orientationPending = false,
        )

        assertTrue(before)
        assertFalse(after)
    }

    @Test
    fun `the first placement keeps the cover while the screen is still turning`() {
        assertTrue(
            showPlayerBlackLayer(
                showsPicture = true,
                videoAspectRatio = 16.0 / 9.0,
                orientationPending = true,
            ),
        )
    }
}
