package com.cc3301.ccplayer.playback

/** 视频显示尺寸：已按旋转元数据校正的宽高（`video-out-params/dw`、`dh`）。 */
data class VideoDisplaySize(val width: Int, val height: Int) {
    val aspectRatio: Double get() = width.toDouble() / height
}

/** 画面视图矩形的像素尺寸：播放核心窗口尺寸取它。 */
internal data class ViewRectSize(val width: Int, val height: Int)

/**
 * 播放核心视口：已下发的画面视图矩形尺寸。
 *
 * 窗口尺寸取画面视图矩形的像素尺寸，与视频显示尺寸无关。挂载与视图矩形变化各下发一次，
 * 同一个尺寸不重复写。状态只在下面这些同步方法里读写。
 */
internal class VideoViewport {

    /** 已下发的视图矩形尺寸；还没下发过时为 null。 */
    private var issuedSize: ViewRectSize? = null

    /** Surface 挂载：按视图此刻的矩形下发一次；视图还没布局时不下发，等尺寸到达那一次。 */
    @Synchronized
    fun onSurfaceMounted(viewRectWidth: Int, viewRectHeight: Int): ViewRectSize? {
        val size = viewRect(viewRectWidth, viewRectHeight) ?: return null
        issuedSize = size
        return size
    }

    /** 画面视图矩形变化：与已下发尺寸不同才返回要下发的尺寸。 */
    @Synchronized
    fun onViewRectChanged(viewRectWidth: Int, viewRectHeight: Int): ViewRectSize? {
        val size = viewRect(viewRectWidth, viewRectHeight) ?: return null
        if (size == issuedSize) return null
        issuedSize = size
        return size
    }

    /** 视图矩形尺寸：两个分量非正表示视图还没布局，不算一次有效下发。 */
    private fun viewRect(width: Int, height: Int): ViewRectSize? =
        if (width > 0 && height > 0) ViewRectSize(width, height) else null
}
