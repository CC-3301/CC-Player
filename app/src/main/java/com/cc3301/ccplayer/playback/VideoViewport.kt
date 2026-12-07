package com.cc3301.ccplayer.playback

/** 视频显示尺寸：已按旋转元数据校正的宽高（`video-out-params/dw`、`dh`）。 */
data class VideoDisplaySize(val width: Int, val height: Int) {
    val aspectRatio: Double get() = width.toDouble() / height
}

/**
 * 播放核心视口：已下发的画面视图矩形尺寸。
 *
 * 窗口尺寸取画面视图矩形的像素尺寸，与视频显示尺寸无关；宿主只在挂载与视图矩形变化时下发，
 * 同一个尺寸不重复写。挂载时视图还没布局（尺寸未知）就不下发，等尺寸到达那一次。
 * 状态只在下面这些同步方法里读写。
 */
internal class VideoViewport {

    /** 已下发的视图矩形尺寸；还没下发过时为 null。 */
    private var issuedSize: VideoDisplaySize? = null

    /** Surface 是否已挂载。 */
    private var mounted = false

    /** Surface 挂载：按视图此刻的矩形下发一次；尺寸未知时返回 null，等尺寸到达再下发。 */
    @Synchronized
    fun onSurfaceMounted(width: Int, height: Int): VideoDisplaySize? {
        mounted = true
        if (width <= 0 || height <= 0) return null
        val size = VideoDisplaySize(width, height)
        issuedSize = size
        return size
    }

    /** Surface 分离：其后视图矩形变化不下发，等下一次挂载。 */
    @Synchronized
    fun onSurfaceDetached() {
        mounted = false
    }

    /** 画面视图矩形变化：已挂载且与已下发尺寸不同才返回要下发的尺寸；未挂载或尺寸相同返回 null。 */
    @Synchronized
    fun onViewRectChanged(width: Int, height: Int): VideoDisplaySize? {
        if (width <= 0 || height <= 0) return null
        if (!mounted) return null
        val size = VideoDisplaySize(width, height)
        if (size == issuedSize) return null
        issuedSize = size
        return size
    }
}
