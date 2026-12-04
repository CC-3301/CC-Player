package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放核心视口：尺寸成对读入，一个会话最多下发一次，只认当前加载。 */
class VideoViewportTest {

    private val viewport = VideoViewport()

    @Test
    fun `重配后读到的一对尺寸被采纳并给出首次下发`() {
        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)

        assertEquals(VideoDisplaySize(1280, 720), read?.size)
        assertTrue(read!!.issueViewport)
        assertEquals(VideoDisplaySize(1280, 720), viewport.size)
    }

    @Test
    fun `同一会话内尺寸再变只记录，不再下发`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)

        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        assertEquals(VideoDisplaySize(1920, 1080), read?.size)
        assertFalse(read!!.issueViewport)
        assertEquals(VideoDisplaySize(1920, 1080), viewport.size)
    }

    @Test
    fun `新目标开始后同尺寸重新允许下发一次`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)

        viewport.beginSession()
        val read = viewport.onVideoReconfigured(path = NEXT_TARGET, target = NEXT_TARGET, width = 1280, height = 720)

        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `Surface 重挂后按当前尺寸重新下发一次`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)

        assertEquals(VideoDisplaySize(1280, 720), viewport.onSurfaceMounted())
        assertFalse(
            viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)!!.issueViewport,
        )
    }

    @Test
    fun `Surface 挂载时尺寸未知不下发，尺寸到达才下发一次`() {
        assertNull(viewport.onSurfaceMounted())

        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)

        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `文件标识与当前加载目标不一致的尺寸被丢弃`() {
        val read = viewport.onVideoReconfigured(path = OTHER_TARGET, target = TARGET, width = 1280, height = 720)

        assertNull(read)
        assertNull(viewport.size)
    }

    @Test
    fun `丢弃的尺寸不占本会话的下发机会`() {
        viewport.onVideoReconfigured(path = OTHER_TARGET, target = TARGET, width = 1280, height = 720)

        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)

        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `非正尺寸被丢弃`() {
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 0, height = 720))
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 0))
        assertNull(viewport.size)
    }

    @Test
    fun `没有当前加载目标时尺寸被丢弃`() {
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = null, width = 1280, height = 720))
        assertNull(viewport.size)
    }

    private companion object {
        const val TARGET = "root/a.mkv"
        const val NEXT_TARGET = "root/b.mkv"
        const val OTHER_TARGET = "root/c.mkv"
    }
}
