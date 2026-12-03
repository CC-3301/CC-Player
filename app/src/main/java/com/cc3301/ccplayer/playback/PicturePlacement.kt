package com.cc3301.ccplayer.playback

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

/**
 * 画面摆放：屏幕上该显示什么、视图几何与黑底的唯一产出。
 *
 * 输入事实只有这几条：已提交的容器尺寸、屏上有没有画面与该用的比例、是否还在等屏幕方向、
 * 屏上这一帧所属目标的视口有没有写入。
 * 界面只读 [viewport] 与 [blackLayer] 这两个结论，不自行组合黑底判据。
 *
 * 黑底是闸：没有可显示画面、还在等屏幕方向、比例未知、视口未写入，任一成立就铺，都不成立就撤。
 * 播放核心视口固定为视频显示尺寸，因此撤黑不需要等播放核心按当前矩形重画。
 */
data class PicturePlacement(
    /** 已提交的容器尺寸：容器尺寸变化当场提交。 */
    val containerWidth: Float = 0f,
    val containerHeight: Float = 0f,
    /** 屏上有没有可显示的画面。 */
    val showsPicture: Boolean = false,
    /** 屏上那一帧该用的比例；未知为 null。 */
    val aspectRatio: Double? = null,
    /** 是否还在等屏幕方向：进页方向等待的输入事实。 */
    val orientationPending: Boolean = false,
    /**
     * 屏上这一帧所属目标的播放核心视口还没按当前视频显示尺寸写入。
     *
     * 未写入时播放核心按旧视口渲染进新尺寸缓冲，露出来就是花屏；因此撤黑要等写入回报（ADR-0055）。
     */
    val viewportPending: Boolean = false,
) {
    /** 画面视图矩形：视频比例在容器内的最大内接矩形并居中，黑边由页面背景提供。 */
    val viewport: PictureViewport
        get() = pictureViewport(containerWidth, containerHeight, aspectRatio)

    /** 此刻是否盖着黑底：闸的当前值。 */
    val blackLayer: Boolean
        get() = !showsPicture || orientationPending || viewportPending || !hasKnownVideoAspectRatio(aspectRatio)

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

    /** 喂入视口写入事实。 */
    internal fun withViewportPending(pending: Boolean): PicturePlacement =
        copy(viewportPending = pending)
}
