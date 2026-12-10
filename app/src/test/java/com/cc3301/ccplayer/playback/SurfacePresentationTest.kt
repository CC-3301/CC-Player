package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 派生规则的事实组合表：屏上那一帧、视频轨与片尾黑底决定画面与比例。 */
class SurfacePresentationTest {

    private data class Row(
        val screenFrame: ScreenFrame,
        val targetHasVideo: Boolean,
        val holdBlack: Boolean,
        val showsPicture: Boolean,
        val aspectRatio: Double?,
    )

    private val rows = listOf(
        // 屏上没有可沿用的帧：黑底盖着，矩形按目标比例先放对。
        Row(ScreenFrame.None, targetHasVideo = true, holdBlack = false, showsPicture = false, aspectRatio = TARGET_RATIO),
        Row(ScreenFrame.None, targetHasVideo = true, holdBlack = true, showsPicture = false, aspectRatio = TARGET_RATIO),
        Row(ScreenFrame.None, targetHasVideo = false, holdBlack = false, showsPicture = false, aspectRatio = TARGET_RATIO),
        // 屏上是当前加载的画面：比例换成新文件。
        Row(ScreenFrame.Target, targetHasVideo = true, holdBlack = false, showsPicture = true, aspectRatio = TARGET_RATIO),
        Row(ScreenFrame.Target, targetHasVideo = true, holdBlack = true, showsPicture = false, aspectRatio = TARGET_RATIO),
        Row(ScreenFrame.Target, targetHasVideo = false, holdBlack = false, showsPicture = false, aspectRatio = TARGET_RATIO),
    )

    @Test
    fun `画面与比例按屏上那一帧决定`() {
        for (row in rows) {
            val presentation = deriveSurfacePresentation(
                screenFrame = row.screenFrame,
                targetHasVideo = row.targetHasVideo,
                holdBlack = row.holdBlack,
                targetAspectRatio = TARGET_RATIO,
            )
            assertEquals(row.toString(), row.showsPicture, presentation.showsPicture)
            assertEquals(row.toString(), row.aspectRatio, presentation.aspectRatio)
        }
    }

    @Test
    fun `比例未知时保持未知，不回退另一个比例`() {
        val target = deriveSurfacePresentation(
            screenFrame = ScreenFrame.Target,
            targetHasVideo = true,
            holdBlack = false,
            targetAspectRatio = null,
        )
        assertNull(target.aspectRatio)
    }

    @Test
    fun `黑屏无提示标记只随显式事实带出，有画面时不算黑屏`() {
        val quiet = deriveSurfacePresentation(
            screenFrame = ScreenFrame.None,
            targetHasVideo = true,
            holdBlack = false,
            targetAspectRatio = TARGET_RATIO,
            quietBlack = true,
        )
        assertTrue(quiet.quietBlack)
        assertFalse(quiet.showsPicture)

        val picture = deriveSurfacePresentation(
            screenFrame = ScreenFrame.Target,
            targetHasVideo = true,
            holdBlack = false,
            targetAspectRatio = TARGET_RATIO,
            quietBlack = true,
        )
        assertFalse(picture.quietBlack)
        assertTrue(picture.showsPicture)
    }

    private companion object {
        const val TARGET_RATIO = 9.0 / 16.0
    }
}
