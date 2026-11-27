package com.cc3301.ccplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 画面视图冻结：暂停态容器尺寸变化期间停在变化前的尺寸，新视口帧上屏后才切到新尺寸。 */
class PictureViewFreezeTest {

    @Test
    fun `暂停态容器尺寸变化冻结在变化前的尺寸与位置`() {
        val frozen = PictureViewFreeze(width = 1600f, height = 2560f)
            .withFrame(
                containerWidth = 2560f,
                containerHeight = 1600f,
                holdsFrame = true,
                viewportRevision = 0,
            )

        // 容器变了，画面视图不动：旧帧不会被拉伸到新视口。
        assertEquals(1600f, frozen.width, 0f)
        assertEquals(2560f, frozen.height, 0f)
        assertTrue(frozen.awaitingViewportFrame)
    }

    @Test
    fun `新视口帧就绪后同一次切到新尺寸`() {
        val frozen = PictureViewFreeze(width = 1600f, height = 2560f)
            .withFrame(containerWidth = 2560f, containerHeight = 1600f, holdsFrame = true, viewportRevision = 3)
        assertTrue(frozen.awaitingViewportFrame)

        // 帧还没上屏：继续用变化前的尺寸。
        val waiting = frozen.withFrame(
            containerWidth = 2560f,
            containerHeight = 1600f,
            holdsFrame = true,
            viewportRevision = 3,
        )
        assertEquals(1600f, waiting.width, 0f)
        assertEquals(2560f, waiting.height, 0f)

        // 新视口帧上屏：同一次切到新尺寸。
        val switched = waiting.withFrame(
            containerWidth = 2560f,
            containerHeight = 1600f,
            holdsFrame = true,
            viewportRevision = 4,
        )
        assertEquals(2560f, switched.width, 0f)
        assertEquals(1600f, switched.height, 0f)
        assertFalse(switched.awaitingViewportFrame)
    }

    @Test
    fun `连续尺寸变化按最后一次切换`() {
        var hold = PictureViewFreeze(width = 1600f, height = 2560f)
            .withFrame(containerWidth = 1700f, containerHeight = 2560f, holdsFrame = true, viewportRevision = 7)
        hold = hold.withFrame(containerWidth = 1800f, containerHeight = 2560f, holdsFrame = true, viewportRevision = 7)
        hold = hold.withFrame(containerWidth = 2560f, containerHeight = 1600f, holdsFrame = true, viewportRevision = 7)
        // 一批变化期间一直是变化前的尺寸。
        assertEquals(1600f, hold.width, 0f)
        assertEquals(2560f, hold.height, 0f)

        val switched = hold.withFrame(
            containerWidth = 2560f,
            containerHeight = 1600f,
            holdsFrame = true,
            viewportRevision = 8,
        )
        assertEquals(2560f, switched.width, 0f)
        assertEquals(1600f, switched.height, 0f)
    }

    @Test
    fun `播放态容器尺寸变化不冻结`() {
        val followed = PictureViewFreeze(width = 1600f, height = 2560f)
            .withFrame(containerWidth = 2560f, containerHeight = 1600f, holdsFrame = false, viewportRevision = 0)

        // 新帧自然按新尺寸出图：视图直接跟随容器。
        assertEquals(2560f, followed.width, 0f)
        assertEquals(1600f, followed.height, 0f)
        assertFalse(followed.awaitingViewportFrame)
    }

    @Test
    fun `冻结期间恢复播放立即跟随容器`() {
        val frozen = PictureViewFreeze(width = 1600f, height = 2560f)
            .withFrame(containerWidth = 2560f, containerHeight = 1600f, holdsFrame = true, viewportRevision = 0)
        assertTrue(frozen.awaitingViewportFrame)

        val resumed = frozen.withFrame(
            containerWidth = 2560f,
            containerHeight = 1600f,
            holdsFrame = false,
            viewportRevision = 0,
        )
        assertEquals(2560f, resumed.width, 0f)
        assertEquals(1600f, resumed.height, 0f)
        assertFalse(resumed.awaitingViewportFrame)
    }
}
