package com.cc3301.ccplayer.playback

/** 屏幕上停着的是哪一帧；画面事实只有这一个枚举。 */
enum class ScreenFrame {
    /** 屏幕上没有可沿用的画面：首次打开还没出帧、Surface 重建、目标接管后仍无帧。 */
    None,

    /** 切集前那次播放的画面；目标画面接管前一直留在屏上。 */
    Origin,

    /** 当前加载自己的画面，已确认接管视频输出。 */
    Target,
}

/**
 * 屏幕上那一帧该显示什么：画面摆放的内部派生事实，不对外暴露。
 *
 * [showsPicture] 与 [aspectRatio] 是 [PicturePlacement] 的输入事实；
 * [quietBlack] 为真表示这次黑屏不显示缓冲提示：只有后台切集、播放态回前台撤帧
 * 与视图矩形重设撤帧这三类黑屏。
 * [targetHasVideo] 是当前加载是否有视频轨：没有视频轨的条目没有视频方向。
 */
internal data class SurfacePresentation(
    val showsPicture: Boolean = false,
    val aspectRatio: Double? = null,
    val quietBlack: Boolean = false,
    val targetHasVideo: Boolean = true,
)

/**
 * 唯一的派生规则。
 *
 * 有画面：屏上有帧（[ScreenFrame.Origin] 或 [ScreenFrame.Target]）、当前集有视频轨，且没有挂起黑底。
 * 没有画面（铺黑底）：当前集没有视频轨；[holdBlack] 挂起；屏上没有可沿用的帧。
 *
 * [holdBlack] 是控制层已经判定好的显式事实（片尾黑底、无帧兜底），这里不再跨阶段现算。
 *
 * 比例按「该显示的那一帧」取：屏上有帧时用那一帧的比例——原片画面用切集起点的原片比例
 * （未知就是未知，不回退读引擎当前值，否则会被新文件上报的比例带偏），当前画面用引擎上报的比例；
 * 还没有画面时用目标比例，黑底盖着先把矩形放对，撤黑时几何不跳；目标比例未知才没有比例、铺满容器。
 */
internal fun deriveSurfacePresentation(
    screenFrame: ScreenFrame,
    targetHasVideo: Boolean,
    holdBlack: Boolean,
    originAspectRatio: Double?,
    targetAspectRatio: Double?,
    quietBlack: Boolean = false,
): SurfacePresentation {
    val showsPicture = when {
        !targetHasVideo -> false
        holdBlack -> false
        else -> screenFrame != ScreenFrame.None
    }
    val aspectRatio = when (screenFrame) {
        ScreenFrame.Target -> targetAspectRatio
        ScreenFrame.Origin -> originAspectRatio
        // 还没有画面：黑底盖着按目标比例把矩形先放对，撤黑那一帧不出现版式跳变。
        ScreenFrame.None -> targetAspectRatio
    }
    return SurfacePresentation(
        showsPicture = showsPicture,
        aspectRatio = aspectRatio,
        quietBlack = quietBlack && !showsPicture,
        targetHasVideo = targetHasVideo,
    )
}
