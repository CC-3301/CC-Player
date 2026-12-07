package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 播放核心视口：窗口尺寸取画面视图矩形，挂载与矩形变化各下发一次，同一尺寸不重复写。 */
class VideoViewportTest {

    private val viewport = VideoViewport()

    @Test
    fun `挂载时按视图矩形下发一次`() {
        assertEquals(VideoDisplaySize(1600, 900), viewport.onSurfaceMounted(1600, 900))
    }

    @Test
    fun `同一视图尺寸不重复下发`() {
        viewport.onSurfaceMounted(1600, 900)

        assertNull(viewport.onViewRectChanged(1600, 900))
    }

    @Test
    fun `视图矩形变化才下发新尺寸`() {
        viewport.onSurfaceMounted(1600, 900)

        assertEquals(VideoDisplaySize(1600, 1200), viewport.onViewRectChanged(1600, 1200))
        // 换过之后再回到旧尺寸同样是一次变化。
        assertEquals(VideoDisplaySize(1600, 900), viewport.onViewRectChanged(1600, 900))
    }

    @Test
    fun `未挂载时的视图矩形变化不下发`() {
        assertNull(viewport.onViewRectChanged(1600, 1200))

        // 挂载按视图此刻的矩形下发，与未挂载时那次变化无关。
        assertEquals(VideoDisplaySize(1600, 1200), viewport.onSurfaceMounted(1600, 1200))
    }

    @Test
    fun `挂载时尺寸未知不下发，尺寸到达后下发一次`() {
        assertNull(viewport.onSurfaceMounted(0, 0))

        assertEquals(VideoDisplaySize(1600, 900), viewport.onViewRectChanged(1600, 900))
    }

    @Test
    fun `分离后尺寸变化不下发，再挂载按当时矩形下发`() {
        viewport.onSurfaceMounted(1600, 900)
        viewport.onSurfaceDetached()

        assertNull(viewport.onViewRectChanged(1600, 1200))
        assertEquals(VideoDisplaySize(1600, 1200), viewport.onSurfaceMounted(1600, 1200))
    }

    @Test
    fun `非正尺寸不下发`() {
        viewport.onSurfaceMounted(1600, 900)

        assertNull(viewport.onViewRectChanged(0, 900))
        assertNull(viewport.onViewRectChanged(1600, 0))
        assertNull(viewport.onSurfaceMounted(0, 900))
    }
}
