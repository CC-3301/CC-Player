package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放核心视口：尺寸成对读入，同一尺寸不重复上报，比例变了才重设。 */
class VideoViewportTest {

    private val viewport = VideoViewport()

    @Test
    fun `重配后读到的一对尺寸被采纳并给出首次下发`() {
        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        assertEquals(VideoDisplaySize(1920, 1080), read?.size)
        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `同一目标内尺寸再变只记录，不再下发`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1280, height = 720)

        assertEquals(VideoDisplaySize(1280, 720), read?.size)
        assertFalse(read!!.issueViewport)
    }

    @Test
    fun `比例相同的不同分辨率不重设几何`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        viewport.beginSession()
        val read = viewport.onVideoReconfigured(path = NEXT_TARGET, target = NEXT_TARGET, width = 1280, height = 720)

        assertEquals(VideoDisplaySize(1280, 720), read?.size)
        assertFalse(read!!.issueViewport)

        // 比例再变必须重设：沿用旧几何会把新画面缩进旧比例，屏上被压扁。
        assertTrue(
            viewport.onVideoReconfigured(path = NEXT_TARGET, target = NEXT_TARGET, width = 1440, height = 1080)!!
                .issueViewport,
        )
    }

    @Test
    fun `比例变化时重设一次`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        viewport.beginSession()
        val read = viewport.onVideoReconfigured(path = NEXT_TARGET, target = NEXT_TARGET, width = 1440, height = 1080)

        assertTrue(read!!.issueViewport)

        // 同一目标内的后续尺寸只记录：本目标的重设额度已经用掉。
        val later = viewport.onVideoReconfigured(path = NEXT_TARGET, target = NEXT_TARGET, width = 1280, height = 960)
        assertFalse(later!!.issueViewport)
    }

    @Test
    fun `Surface 重挂后按当前尺寸重新下发一次`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        assertEquals(VideoDisplaySize(1920, 1080), viewport.onSurfaceMounted())
        // 挂载时已按这个尺寸写过一次，重配读到同一尺寸不重复上报。
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080))
    }

    @Test
    fun `Surface 挂载时本目标尺寸未到不下发，尺寸到了按挂载时机写一次`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        // 新目标开始后尺寸还没到：挂载不能拿上一个目标的尺寸下发。
        viewport.beginSession()
        assertNull(viewport.onSurfaceMounted())

        // 尺寸到了按挂载时机补写一次：同比例也要写，新几何在挂载时已被重置。
        val read = viewport.onVideoReconfigured(path = NEXT_TARGET, target = NEXT_TARGET, width = 1280, height = 720)
        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `Surface 挂载时尺寸未知不下发，尺寸到达才下发一次`() {
        assertNull(viewport.onSurfaceMounted())

        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `文件标识与当前加载目标不一致的尺寸被丢弃`() {
        val read = viewport.onVideoReconfigured(path = OTHER_TARGET, target = TARGET, width = 1920, height = 1080)

        assertNull(read)
        // 丢弃的尺寸不占本目标的下发额度：归属正确的那一次照常下发。
        assertTrue(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)!!.issueViewport)
    }

    @Test
    fun `非正尺寸被丢弃`() {
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 0, height = 1080))
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 0))
        assertTrue(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)!!.issueViewport)
    }

    @Test
    fun `视频轨关闭期间与重新开启后同一目标不再采纳重配尺寸`() {
        viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 2160, height = 3840)

        viewport.onVideoTrackDisabled()
        // 关闭视频轨时的默认显示尺寸不采纳。
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 960, height = 540))
        viewport.onVideoTrackEnabled()
        // 重新开启后的首份重配仍是那个默认尺寸，也不采纳。
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 960, height = 540))
        // 已读到的本目标尺寸不变：Surface 重挂仍按它下发。
        assertEquals(VideoDisplaySize(2160, 3840), viewport.onSurfaceMounted())

        // 新目标开始后照常采纳。
        viewport.beginSession()
        val read = viewport.onVideoReconfigured(path = NEXT_TARGET, target = NEXT_TARGET, width = 1920, height = 1080)
        assertEquals(VideoDisplaySize(1920, 1080), read?.size)
        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `视频轨开始前尺寸未到，重新开启后照常采纳`() {
        viewport.onVideoTrackDisabled()
        viewport.onVideoTrackEnabled()

        val read = viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)

        assertEquals(VideoDisplaySize(1920, 1080), read?.size)
        assertTrue(read!!.issueViewport)
    }

    @Test
    fun `没有当前加载目标时尺寸被丢弃`() {
        assertNull(viewport.onVideoReconfigured(path = TARGET, target = null, width = 1920, height = 1080))
        assertTrue(viewport.onVideoReconfigured(path = TARGET, target = TARGET, width = 1920, height = 1080)!!.issueViewport)
    }

    private companion object {
        const val TARGET = "root/a.mkv"
        const val NEXT_TARGET = "root/b.mkv"
        const val OTHER_TARGET = "root/c.mkv"
    }
}
