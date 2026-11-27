package com.cc3301.ccplayer.ui

/**
 * 画面视图几何：暂停态容器尺寸变化期间冻结在变化前的尺寸与位置，
 * 播放核心按新视口重解出帧（[viewportRevision] 变化）后同一次切到新尺寸。
 *
 * 播放态与没有画面时不冻结：新帧自然按新尺寸出图。
 */
data class PictureViewFreeze(
    /** 画面视图当前使用的宽度，单位像素。 */
    val width: Float,
    /** 画面视图当前使用的高度，单位像素。 */
    val height: Float,
    /** 已冻结在变化前的尺寸，在等新视口帧。 */
    val awaitingViewportFrame: Boolean = false,
    /** 冻结开始时播放核心的视口版本。 */
    val viewportRevision: Int = 0,
) {
    /**
     * 每帧喂一次容器尺寸与画面事实。
     *
     * [holdsFrame] 为真是暂停态且有画面：画面不会自己按新尺寸重画，容器一变就冻结。
     * [viewportRevision] 由控制层在按新视口重解出帧时推进，变化即同一次切到新尺寸。
     */
    fun withFrame(
        containerWidth: Float,
        containerHeight: Float,
        holdsFrame: Boolean,
        viewportRevision: Int,
    ): PictureViewFreeze = when {
        // 播放态没有停住的旧帧：视图直接跟随容器，新帧按新尺寸出图。
        !holdsFrame -> PictureViewFreeze(containerWidth, containerHeight, viewportRevision = viewportRevision)
        // 新视口帧已就绪：视图与播放核心的视口同一次切到新尺寸。
        awaitingViewportFrame && viewportRevision != this.viewportRevision ->
            PictureViewFreeze(containerWidth, containerHeight, viewportRevision = viewportRevision)
        // 容器变了：冻结在变化前的尺寸与位置，等新视口帧。
        !awaitingViewportFrame && (width != containerWidth || height != containerHeight) ->
            PictureViewFreeze(width, height, awaitingViewportFrame = true, viewportRevision = viewportRevision)
        else -> this
    }
}
