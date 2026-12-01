package com.cc3301.ccplayer.playback

/** 画面视图矩形：坐标与尺寸相对容器左上角，单位像素。 */
data class PictureViewport(val left: Float, val top: Float, val width: Float, val height: Float)

/**
 * 重绘理由：只决定请求时机与撤黑条件，回执与去重只有一份实现。
 *
 * [Restore] 恢复等新帧、[SwitchRect] 切集换矩形、[Geometry] 容器几何提交。
 */
enum class PictureRedrawReason(val label: String) {
    Restore("恢复"),
    SwitchRect("切集换矩形"),
    Geometry("几何变化"),
}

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
 * 画面摆放：视图几何、黑底与几何重绘判据的唯一所有者。
 *
 * 事实只有这几条：已提交的容器尺寸、视频比例、屏上有没有画面、是否还在等屏幕方向、视口帧是否就绪。
 * 界面只读 [viewport] 与 [blackLayer]，不自行组合判据。
 *
 * 黑底是闸：该铺的条件（没画面、等方向、比例未知）成立就铺；已经铺着时，撤黑要等 [viewportFrameReady]，
 * 否则会露出按旧视口渲染的那一帧。视图矩形每次变化都作废视口帧就绪，判据是矩形值本身，
 * 不按变化来源分别处理；但不因此把没盖着的画面盖黑：转屏过程中画面只等比缩放，不黑屏。
 */
data class PicturePlacement(
    /** 已提交的容器尺寸：由几何稳定窗口决定，转屏的中间尺寸不进这里。 */
    val containerWidth: Float = 0f,
    val containerHeight: Float = 0f,
    /** 屏上那一帧该用的比例；未知为 null。 */
    val videoAspectRatio: Double? = null,
    /** 屏上有没有可显示的画面，取控制层派生的屏幕呈现。 */
    val showsPicture: Boolean = false,
    /** 还在等屏幕转向视频方向。 */
    val orientationPending: Boolean = false,
    /** 播放核心按当前几何出过一帧。 */
    val viewportFrameReady: Boolean = false,
    /** 此刻是否盖着黑底；闸的当前值。 */
    val blackLayer: Boolean = true,
) {
    val viewport: PictureViewport
        get() = pictureViewport(containerWidth, containerHeight, videoAspectRatio)

    /** 喂入除容器尺寸以外的事实：视图矩形随之变化时作废视口帧就绪。 */
    fun withFacts(
        videoAspectRatio: Double?,
        showsPicture: Boolean,
        orientationPending: Boolean,
    ): PicturePlacement = settle(
        copy(
            videoAspectRatio = videoAspectRatio,
            showsPicture = showsPicture,
            orientationPending = orientationPending,
        ),
    )

    /** 提交容器尺寸：视图矩形随之变化时作废视口帧就绪。 */
    fun withGeometry(containerWidth: Float, containerHeight: Float): PicturePlacement = settle(
        copy(containerWidth = containerWidth, containerHeight = containerHeight),
    )

    /** 播放核心按当前几何出过一帧：视口帧就绪。 */
    fun withViewportFrame(): PicturePlacement = copy(viewportFrameReady = true).settleBlack()

    /**
     * 推进一次：画面矩形的尺寸变了就作废视口帧就绪，再推进黑底闸。
     *
     * 比例从未知到已知会让矩形从铺满换成内接，容器尺寸变化也会让矩形换掉；
     * 两条都按矩形值判，不为变化来源各写一次。只挪位置不改变渲染尺寸，缓冲仍然有效，就绪保持。
     */
    private fun settle(next: PicturePlacement): PicturePlacement {
        val before = viewport
        val after = next.viewport
        val resized = before.width != after.width || before.height != after.height
        return next.copy(viewportFrameReady = next.viewportFrameReady && !resized).settleBlack()
    }

    private fun settleBlack(): PicturePlacement {
        val wanted = !showsPicture || orientationPending || !hasKnownVideoAspectRatio(videoAspectRatio)
        // 已经盖着就不在视口帧就绪前撤：否则按旧视口渲染的那一帧会露出来。
        return copy(blackLayer = wanted || (blackLayer && !viewportFrameReady))
    }
}
