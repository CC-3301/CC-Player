package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.playback.PicturePlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 切集的画面视图几何：旧画面按旧比例摆，采用目标比例后按新比例重新内接并居中。
 */
class PlayerSwitchViewportTest {
    @Test
    fun `切集旧画面按旧比例摆放，目标首帧上屏后按新比例重新内接`() {
        // 切集起点：16:9 的画面在同比例的容器里铺满。
        val origin = placement(ORIGIN_RATIO).viewport
        assertEquals(0f, origin.left, TOLERANCE)
        assertEquals(0f, origin.top, TOLERANCE)
        assertEquals(CONTAINER_WIDTH, origin.width, TOLERANCE)
        assertEquals(CONTAINER_HEIGHT, origin.height, TOLERANCE)
        // 目标首帧上屏：竖屏目标在同一容器里内接、左右居中，不再是旧矩形的尺寸。
        val target = placement(TARGET_RATIO).viewport
        val expectedWidth = (CONTAINER_HEIGHT * TARGET_RATIO).toFloat()
        assertEquals(expectedWidth, target.width, TOLERANCE)
        assertEquals((CONTAINER_WIDTH - expectedWidth) / 2f, target.left, TOLERANCE)
        assertEquals(CONTAINER_HEIGHT, target.height, TOLERANCE)
    }

    @Test
    fun `切集两段都有画面：采用比例不靠撤帧铺黑`() {
        // 旧画面与目标画面都算有画面：换比例那一次不经过黑底。
        val origin = placement(ORIGIN_RATIO)
        assertFalse(origin.blackLayer)
        val target = origin.withFacts(
            videoAspectRatio = TARGET_RATIO,
            showsPicture = true,
            orientationPending = false,
        )
        assertFalse(target.blackLayer)
    }

    /** 屏上已有画面、视口帧已就绪的摆放结论。 */
    private fun placement(ratio: Double?): PicturePlacement = PicturePlacement()
        .withGeometry(CONTAINER_WIDTH, CONTAINER_HEIGHT)
        .withFacts(videoAspectRatio = ratio, showsPicture = true, orientationPending = false)
        .withViewportFrame()

    private companion object {
        const val CONTAINER_WIDTH = 1600f
        const val CONTAINER_HEIGHT = 900f
        const val ORIGIN_RATIO = 16.0 / 9.0
        const val TARGET_RATIO = 9.0 / 16.0
        const val TOLERANCE = 0.0001f
    }
}
