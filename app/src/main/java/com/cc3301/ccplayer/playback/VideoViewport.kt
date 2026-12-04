package com.cc3301.ccplayer.playback

import kotlin.math.roundToInt

/** 视频显示尺寸：已按旋转元数据校正的宽高（`dwidth`/`dheight`）。 */
data class VideoDisplaySize(val width: Int, val height: Int) {
    val aspectRatio: Double get() = width.toDouble() / height
}

/**
 * 播放核心视口：成对发布的视频显示尺寸。
 *
 * `dwidth`/`dheight` 分别到达，两个分量都为正才成对发布；同一尺寸重复到达不再发布。
 * 读取方只读 [size] 这一个不可变引用，不会读到一半新、一半旧。
 * 状态回调线程写，视频输出线程读。
 */
internal class VideoViewport {
    private var displayWidth = 0
    private var displayHeight = 0

    /** 已发布的视口尺寸；还没拿到完整的视频显示尺寸时为 null。 */
    @Volatile
    var size: VideoDisplaySize? = null
        private set

    /** 记录 `dwidth`：成对且变化时返回本次要下发的尺寸。 */
    fun onDisplayWidth(value: Int): VideoDisplaySize? {
        displayWidth = value
        return publish()
    }

    /** 记录 `dheight`：成对且变化时返回本次要下发的尺寸。 */
    fun onDisplayHeight(value: Int): VideoDisplaySize? {
        displayHeight = value
        return publish()
    }

    /**
     * 已回报的缓冲钉住尺寸是否与当前视口一致：一致才允许下发视口。
     * 视口未知或回报尺寸不同都返回 false，留到下一次回报。
     */
    fun isPinnedAt(pinned: VideoDisplaySize?): Boolean {
        val current = size ?: return false
        return current == pinned
    }

    /**
     * 与画面参数一致的缓存尺寸：帧宽乘像素宽高比换算成显示宽后与缓存相等（允许宽高互换）才给；
     * 像素宽高比未知时直接给缓存，宁可多一次重钉也不能死黑。
     */
    fun sizeMatchingFrame(frameWidth: Int?, frameHeight: Int?, pixelAspectRatio: Double?): VideoDisplaySize? {
        val current = size ?: return null
        val ratio = pixelAspectRatio?.takeIf { it > 0 && it.isFinite() } ?: return current
        val width = frameWidth ?: return null
        val height = frameHeight ?: return null
        if (width <= 0 || height <= 0) return null
        val displayWidth = (width * ratio).roundToInt()
        val sameOrder = current.width == displayWidth && current.height == height
        val swapped = current.width == height && current.height == displayWidth
        return current.takeIf { sameOrder || swapped }
    }

    private fun publish(): VideoDisplaySize? {
        val width = displayWidth
        val height = displayHeight
        if (width <= 0 || height <= 0) return null
        val next = VideoDisplaySize(width, height)
        if (size == next) return null
        size = next
        return next
    }
}
