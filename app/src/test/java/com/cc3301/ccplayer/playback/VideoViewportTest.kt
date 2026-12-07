package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 播放核心视口：窗口尺寸取画面视图矩形，挂载与矩形变化各下发一次，同一尺寸不重复写。 */
class VideoViewportTest {

    private val viewport = VideoViewport()

    @Test
    fun `挂载时按视图矩形下发一次`() {
        assertEquals(ViewRectSize(1600, 900), viewport.onSurfaceMounted(1600, 900))
    }

    @Test
    fun `同一视图尺寸不重复下发`() {
        viewport.onSurfaceMounted(1600, 900)

        assertNull(viewport.onViewRectChanged(1600, 900))
    }

    @Test
    fun `视图矩形变化才下发新尺寸`() {
        viewport.onSurfaceMounted(1600, 900)

        assertEquals(ViewRectSize(1600, 1200), viewport.onViewRectChanged(1600, 1200))
        // 换过之后再回到旧尺寸同样是一次变化。
        assertEquals(ViewRectSize(1600, 900), viewport.onViewRectChanged(1600, 900))
    }

    @Test
    fun `挂载时尺寸未知不下发，尺寸到达后下发一次`() {
        assertNull(viewport.onSurfaceMounted(0, 0))

        assertEquals(ViewRectSize(1600, 900), viewport.onViewRectChanged(1600, 900))
    }

    @Test
    fun `重挂按当时矩形再下发一次`() {
        viewport.onSurfaceMounted(1600, 900)

        // Surface 换了：同一个尺寸也要重写一遍，窗口按这块新表面重设。
        assertEquals(ViewRectSize(1600, 900), viewport.onSurfaceMounted(1600, 900))
        // 换表面时视图也可能已经改了尺寸：按新矩形下发。
        assertEquals(ViewRectSize(1600, 1200), viewport.onSurfaceMounted(1600, 1200))
    }

    @Test
    fun `非正尺寸不下发`() {
        viewport.onSurfaceMounted(1600, 900)

        assertNull(viewport.onViewRectChanged(0, 900))
        assertNull(viewport.onViewRectChanged(1600, 0))
        // 非正尺寸不占下发：真实的矩形变化照常下发。
        assertEquals(ViewRectSize(1600, 1200), viewport.onViewRectChanged(1600, 1200))
        assertNull(viewport.onSurfaceMounted(0, 900))
    }
}
