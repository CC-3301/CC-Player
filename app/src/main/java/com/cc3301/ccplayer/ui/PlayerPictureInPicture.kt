package com.cc3301.ccplayer.ui

import kotlin.math.roundToInt

/** 小窗窗口比例的允许下限：平台只接受 100:239 到 239:100，超出时会抛异常。 */
const val PICTURE_IN_PICTURE_MIN_ASPECT_RATIO = 0.418410

/** 小窗窗口比例的允许上限。 */
const val PICTURE_IN_PICTURE_MAX_ASPECT_RATIO = 2.39

/** 平台校验窗口比例时用的浮点上下界，与系统常量同值。 */
private const val PICTURE_IN_PICTURE_MIN_RATIO_FLOAT = 100f / 239f
private const val PICTURE_IN_PICTURE_MAX_RATIO_FLOAT = 239f / 100f

/** 小窗按钮是否显示：准备期随其余控件隐藏，设备不支持或应用被禁用画中画时隐藏，锁定时顶栏整体不显示。 */
fun playerPictureInPictureButtonVisible(locked: Boolean, preparing: Boolean, available: Boolean): Boolean =
    !locked && !preparing && available

/**
 * 进入小窗的窗口比例：优先当前画面帧/目标比例，没有画面比例时取缓存封面图宽高比，再无则 1:1；
 * 结果钳在平台允许范围内，超出部分在小窗内留黑边。
 */
fun pictureInPictureAspectRatio(
    frameAspectRatio: Double?,
    coverWidth: Int?,
    coverHeight: Int?,
): Double {
    val frame = frameAspectRatio?.takeIf { it.isFinite() && it > 0.0 }
    val cover = if (coverWidth != null && coverHeight != null && coverWidth > 0 && coverHeight > 0) {
        coverWidth.toDouble() / coverHeight
    } else {
        null
    }
    return (frame ?: cover ?: 1.0).coerceIn(
        PICTURE_IN_PICTURE_MIN_ASPECT_RATIO,
        PICTURE_IN_PICTURE_MAX_ASPECT_RATIO,
    )
}

/**
 * 把窗口比例转成平台参数用的宽高整数对。
 * 系统按浮点比值校验上下界，取整后越过下界或上界时退回边界比值。
 */
fun pictureInPictureAspectRational(aspectRatio: Double): Pair<Int, Int> {
    val ratio = aspectRatio.coerceIn(
        PICTURE_IN_PICTURE_MIN_ASPECT_RATIO,
        PICTURE_IN_PICTURE_MAX_ASPECT_RATIO,
    )
    if (ratio <= PICTURE_IN_PICTURE_MIN_ASPECT_RATIO) return 100 to 239
    if (ratio >= PICTURE_IN_PICTURE_MAX_ASPECT_RATIO) return 239 to 100
    val height = 10_000
    val width = (ratio * height).roundToInt()
    val value = width.toFloat() / height.toFloat()
    return when {
        value < PICTURE_IN_PICTURE_MIN_RATIO_FLOAT -> 100 to 239
        value > PICTURE_IN_PICTURE_MAX_RATIO_FLOAT -> 239 to 100
        else -> width to height
    }
}
