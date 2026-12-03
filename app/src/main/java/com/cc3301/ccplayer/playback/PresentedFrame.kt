package com.cc3301.ccplayer.playback

import kotlin.math.abs
import kotlin.math.roundToInt

/** 视图尺寸与摆放给出的画面尺寸之间允许的像素差：尺寸经 dp 换算回像素要取整。 */
private const val VIEW_SIZE_TOLERANCE_PX = 1

/**
 * 画面已就位：撤黑的唯一判据，事实全部由画面载体产出。
 *
 * 三条同时成立才为真：视图矩形已按当前比例提交、缓冲已按视频显示尺寸钉住、
 * 纹理在钉住之后收到过至少一帧。内容信号（PLAYBACK_RESTART、播放位置前进）
 * 只证明这个加载可以出画面，不构成撤黑判据。
 */
data class PresentedFrame(
    /** 视图矩形已按当前比例提交。 */
    val viewportCommitted: Boolean = false,
    /** 缓冲已按视频显示尺寸钉住。 */
    val bufferPinned: Boolean = false,
    /** 纹理在钉住之后收到过至少一帧。 */
    val frameAfterPin: Boolean = false,
) {
    /** 此刻是否已经可显示：撤黑只读这一条。 */
    val presented: Boolean
        get() = viewportCommitted && bufferPinned && frameAfterPin
}

/**
 * 视图矩形是否已按当前比例提交：布局尺寸等于摆放给出的画面尺寸。
 *
 * 位置与尺寸在同一次布局里提交，画面内容的几何由尺寸决定，因此只比尺寸。
 * 容器还没测量时画面尺寸与布局尺寸都是零，那不是一个可显示的矩形。
 */
fun pictureViewportCommitted(
    viewport: PictureViewport,
    laidOutWidth: Int,
    laidOutHeight: Int,
): Boolean {
    val pictureWidth = viewport.width.roundToInt()
    val pictureHeight = viewport.height.roundToInt()
    if (pictureWidth <= 0 || pictureHeight <= 0) return false
    if (laidOutWidth <= 0 || laidOutHeight <= 0) return false
    return abs(laidOutWidth - pictureWidth) <= VIEW_SIZE_TOLERANCE_PX &&
        abs(laidOutHeight - pictureHeight) <= VIEW_SIZE_TOLERANCE_PX
}
