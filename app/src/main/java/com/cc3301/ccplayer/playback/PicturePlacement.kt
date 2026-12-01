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
 * 画面摆放：视图几何与黑底的唯一所有者。
 *
 * 事实只有这几条：已提交的容器尺寸、视频比例、屏上有没有画面、是否还在等屏幕方向。
 * 界面只读 [viewport] 与 [blackLayer]，不自行组合判据。
 *
 * 黑底是闸：没有可显示画面、还在等屏幕方向、比例未知，任一成立就铺，都不成立就撤。
 * 播放核心视口固定为视频显示尺寸，因此撤黑不需要等播放核心按当前矩形重画。
 */
data class PicturePlacement(
    /** 已提交的容器尺寸：容器尺寸变化当场提交。 */
    val containerWidth: Float = 0f,
    val containerHeight: Float = 0f,
    /** 屏上那一帧该用的比例；未知为 null。 */
    val videoAspectRatio: Double? = null,
    /** 屏上有没有可显示的画面，取控制层派生的屏幕呈现。 */
    val showsPicture: Boolean = false,
    /** 还在等屏幕转向视频方向。 */
    val orientationPending: Boolean = false,
    /** 此刻是否盖着黑底；闸的当前值。 */
    val blackLayer: Boolean = true,
) {
    val viewport: PictureViewport
        get() = pictureViewport(containerWidth, containerHeight, videoAspectRatio)

    /** 喂入除容器尺寸以外的事实，再推进黑底闸。 */
    fun withFacts(
        videoAspectRatio: Double?,
        showsPicture: Boolean,
        orientationPending: Boolean,
    ): PicturePlacement = copy(
        videoAspectRatio = videoAspectRatio,
        showsPicture = showsPicture,
        orientationPending = orientationPending,
    ).settleBlack()

    /** 提交容器尺寸，再推进黑底闸。 */
    fun withGeometry(containerWidth: Float, containerHeight: Float): PicturePlacement =
        copy(containerWidth = containerWidth, containerHeight = containerHeight).settleBlack()

    private fun settleBlack(): PicturePlacement {
        val wanted = !showsPicture || orientationPending || !hasKnownVideoAspectRatio(videoAspectRatio)
        return copy(blackLayer = wanted)
    }
}
