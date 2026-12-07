package com.cc3301.ccplayer.playback

import kotlin.math.abs
import kotlin.math.roundToInt

/** 画面视图矩形：坐标与尺寸相对容器左上角，单位像素。 */
data class PictureViewport(val left: Float, val top: Float, val width: Float, val height: Float)

/** 可用比例：合法时原样返回，否则 null。 */
private fun usableAspectRatio(videoAspectRatio: Double?): Double? =
    videoAspectRatio?.takeIf { it.isFinite() && it > 0.0 }

/**
 * 视频比例是否可用：非空、有限且大于 0。
 *
 * 这是唯一判据，朝向判断、画面视图几何与「比例未知期间铺黑」都引用它。
 */
fun hasKnownVideoAspectRatio(videoAspectRatio: Double?): Boolean =
    usableAspectRatio(videoAspectRatio) != null

/**
 * 画面视图矩形：视频比例在容器内的最大内接矩形并居中，黑边由页面背景提供。
 *
 * 比例未知或非正时退回铺满容器（加载中、没有视频轨）；容器尺寸非正时给出零尺寸矩形。
 */
fun pictureViewport(
    containerWidth: Float,
    containerHeight: Float,
    videoAspectRatio: Double?,
): PictureViewport {
    val width = containerWidth.coerceAtLeast(0f)
    val height = containerHeight.coerceAtLeast(0f)
    if (width <= 0f || height <= 0f) return PictureViewport(0f, 0f, 0f, 0f)
    val ratio = usableAspectRatio(videoAspectRatio) ?: return PictureViewport(0f, 0f, width, height)
    return if (width.toDouble() / height > ratio) {
        val pictureWidth = (height * ratio).toFloat()
        PictureViewport(
            left = (width - pictureWidth) / 2f,
            top = 0f,
            width = pictureWidth,
            height = height,
        )
    } else {
        val pictureHeight = (width / ratio).toFloat()
        PictureViewport(
            left = 0f,
            top = (height - pictureHeight) / 2f,
            width = width,
            height = pictureHeight,
        )
    }
}

/** 视图尺寸与摆放给出的画面尺寸之间允许的像素差：尺寸经 dp 换算回像素要取整。 */
private const val VIEW_SIZE_TOLERANCE_PX = 1

/**
 * 视图矩形是否已按当前比例提交：载体回报的视图矩形等于摆放给出的画面尺寸。
 *
 * 位置与尺寸在同一次布局里提交，画面内容的几何由尺寸决定，因此只比尺寸。
 * 容器还没测量时画面尺寸与视图矩形都是零，那不是一个可显示的矩形。
 */
fun pictureViewportCommitted(
    viewport: PictureViewport,
    viewRectWidth: Int,
    viewRectHeight: Int,
): Boolean {
    val pictureWidth = viewport.width.roundToInt()
    val pictureHeight = viewport.height.roundToInt()
    if (pictureWidth <= 0 || pictureHeight <= 0) return false
    if (viewRectWidth <= 0 || viewRectHeight <= 0) return false
    return abs(viewRectWidth - pictureWidth) <= VIEW_SIZE_TOLERANCE_PX &&
        abs(viewRectHeight - pictureHeight) <= VIEW_SIZE_TOLERANCE_PX
}

/**
 * 画面摆放：屏幕上该显示什么、视图几何与黑底的唯一产出。
 *
 * 输入事实只有这几条：已提交的容器尺寸、屏上有没有画面与该用的比例、是否还在等屏幕方向。
 * 界面只读 [viewport] 与 [blackLayer] 这两个结论，不自行组合黑底判据。
 *
 * 黑底是闸：没有可显示画面、还在等屏幕方向、比例未知，任一成立就铺，都不成立就撤。
 * 窗口尺寸取视图矩形（ADR-0055）：矩形变化后要等变化之后到达的帧，撤黑不依赖播放核心按旧矩形重画。
 */
data class PicturePlacement(
    /** 已提交的容器尺寸：容器尺寸变化当场提交。 */
    val containerWidth: Float = 0f,
    val containerHeight: Float = 0f,
    /** 屏上有没有可显示的画面。 */
    val showsPicture: Boolean = false,
    /** 该显示的那一帧该用的比例：有画面时是那一帧的比例，还没有画面时是目标比例；都未知为 null。 */
    val aspectRatio: Double? = null,
    /** 是否还在等屏幕方向：进页方向等待的输入事实。 */
    val orientationPending: Boolean = false,
) {
    /** 画面视图矩形：视频比例在容器内的最大内接矩形并居中，黑边由页面背景提供。 */
    val viewport: PictureViewport
        get() = pictureViewport(containerWidth, containerHeight, aspectRatio)

    /** 此刻是否盖着黑底：闸的当前值。 */
    val blackLayer: Boolean
        get() = !showsPicture || orientationPending || !hasKnownVideoAspectRatio(aspectRatio)

    /** 喂入屏上该显示什么的事实。 */
    internal fun withPresentation(presentation: SurfacePresentation): PicturePlacement = copy(
        showsPicture = presentation.showsPicture,
        aspectRatio = presentation.aspectRatio,
    )

    /** 提交容器尺寸：只改视图几何，不动黑底。 */
    internal fun withGeometry(containerWidth: Float, containerHeight: Float): PicturePlacement =
        copy(containerWidth = containerWidth, containerHeight = containerHeight)

    /** 喂入方向等待事实。 */
    internal fun withOrientationPending(pending: Boolean): PicturePlacement =
        copy(orientationPending = pending)
}
