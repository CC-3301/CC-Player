package com.cc3301.ccplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小窗按钮可用性与窗口比例选择：只测规则结论。 */
class PlayerPictureInPictureTest {

    @Test
    fun `小窗按钮在就绪且设备可用时显示`() {
        assertTrue(playerPictureInPictureButtonVisible(locked = false, preparing = false, available = true))
    }

    @Test
    fun `小窗按钮在准备期、锁定与不可用时隐藏`() {
        assertFalse(playerPictureInPictureButtonVisible(locked = false, preparing = true, available = true))
        assertFalse(playerPictureInPictureButtonVisible(locked = true, preparing = false, available = true))
        assertFalse(playerPictureInPictureButtonVisible(locked = false, preparing = false, available = false))
    }

    @Test
    fun `小窗按钮只在就绪阶段可用，切集期间拦截`() {
        assertTrue(actionAllowed(PlayerAction.PictureInPicture, PlayerScreenPhase.Ready))
        assertFalse(actionAllowed(PlayerAction.PictureInPicture, PlayerScreenPhase.Switching))
        assertFalse(actionAllowed(PlayerAction.PictureInPicture, PlayerScreenPhase.Loading))
        assertFalse(actionAllowed(PlayerAction.PictureInPicture, PlayerScreenPhase.Preparing))
        assertFalse(actionAllowed(PlayerAction.PictureInPicture, PlayerScreenPhase.AwaitingHandover))
        assertFalse(actionAllowed(PlayerAction.PictureInPicture, PlayerScreenPhase.Restoring))
    }

    @Test
    fun `小窗按钮不依赖相邻条目且随栏不可交互置灰`() {
        assertTrue(
            actionEnabled(
                action = PlayerAction.PictureInPicture,
                interactive = true,
                canGoPrevious = false,
                canGoNext = false,
                phase = PlayerScreenPhase.Ready,
            ),
        )
        assertFalse(
            actionEnabled(
                action = PlayerAction.PictureInPicture,
                interactive = false,
                canGoPrevious = true,
                canGoNext = true,
                phase = PlayerScreenPhase.Ready,
            ),
        )
        assertFalse(
            actionEnabled(
                action = PlayerAction.PictureInPicture,
                interactive = true,
                canGoPrevious = true,
                canGoNext = true,
                phase = PlayerScreenPhase.Switching,
            ),
        )
    }

    @Test
    fun `窗口比例优先画面帧比例`() {
        assertEquals(16.0 / 9.0, pictureInPictureAspectRatio(16.0 / 9.0, 300, 900), 1e-9)
    }

    @Test
    fun `没有画面比例时取缓存封面宽高比`() {
        assertEquals(0.75, pictureInPictureAspectRatio(null, 300, 400), 1e-9)
        assertEquals(0.75, pictureInPictureAspectRatio(0.0, 300, 400), 1e-9)
        assertEquals(0.75, pictureInPictureAspectRatio(Double.NaN, 300, 400), 1e-9)
    }

    @Test
    fun `画面比例与封面都没有时取一比一`() {
        assertEquals(1.0, pictureInPictureAspectRatio(null, null, null), 1e-9)
        assertEquals(1.0, pictureInPictureAspectRatio(-1.0, 0, 400), 1e-9)
        assertEquals(1.0, pictureInPictureAspectRatio(null, 400, 0), 1e-9)
    }

    @Test
    fun `窗口比例钳在平台允许范围`() {
        assertEquals(PICTURE_IN_PICTURE_MIN_ASPECT_RATIO, pictureInPictureAspectRatio(0.1, null, null), 1e-9)
        assertEquals(PICTURE_IN_PICTURE_MAX_ASPECT_RATIO, pictureInPictureAspectRatio(9.0, null, null), 1e-9)
        assertEquals(PICTURE_IN_PICTURE_MIN_ASPECT_RATIO, pictureInPictureAspectRatio(null, 100, 1000), 1e-9)
        assertEquals(PICTURE_IN_PICTURE_MAX_ASPECT_RATIO, pictureInPictureAspectRatio(null, 1000, 100), 1e-9)
    }

    @Test
    fun `窗口比例转成平台整数对时始终落在系统校验范围内`() {
        val minValue = 100f / 239f
        val maxValue = 239f / 100f
        listOf(
            PICTURE_IN_PICTURE_MIN_ASPECT_RATIO,
            PICTURE_IN_PICTURE_MIN_ASPECT_RATIO + 0.000001,
            16.0 / 9.0,
            1.0,
            PICTURE_IN_PICTURE_MAX_ASPECT_RATIO - 0.0001,
            PICTURE_IN_PICTURE_MAX_ASPECT_RATIO,
        ).forEach { ratio ->
            val (width, height) = pictureInPictureAspectRational(ratio)
            val value = width.toFloat() / height.toFloat()
            assertTrue("比例 $ratio 转成 $width:$height 越过下限", value >= minValue)
            assertTrue("比例 $ratio 转成 $width:$height 越过上限", value <= maxValue)
        }
    }

    @Test
    fun `窗口比例的下界与上界用边界比值表示`() {
        assertEquals(
            100 to 239,
            pictureInPictureAspectRational(PICTURE_IN_PICTURE_MIN_ASPECT_RATIO),
        )
        assertEquals(
            100 to 239,
            pictureInPictureAspectRational(PICTURE_IN_PICTURE_MIN_ASPECT_RATIO + 0.000001),
        )
        assertEquals(
            239 to 100,
            pictureInPictureAspectRational(PICTURE_IN_PICTURE_MAX_ASPECT_RATIO),
        )
    }

    @Test
    fun `窗口比例超范围输入也钳到边界`() {
        assertEquals(100 to 239, pictureInPictureAspectRational(0.01))
        assertEquals(239 to 100, pictureInPictureAspectRational(100.0))
    }
}
