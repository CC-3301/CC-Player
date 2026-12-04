package com.cc3301.ccplayer.playback

/** 视频显示尺寸：已按旋转元数据校正的宽高（`video-out-params/dw`、`dh`）。 */
data class VideoDisplaySize(val width: Int, val height: Int) {
    val aspectRatio: Double get() = width.toDouble() / height
}

/** 重配后读到的一次显示尺寸：[size] 已采纳，[issueViewport] 为真表示本次要下发一次几何。 */
internal data class VideoViewportRead(val size: VideoDisplaySize, val issueViewport: Boolean)

/**
 * 播放核心视口：当前视频显示尺寸、本目标尺寸是否已到，以及已下发的几何。
 *
 * 尺寸在视频输出重配后成对读入，只认当前加载：mpv 的文件标识与本次加载目标不一致时丢弃。
 * 一个目标只下发一次几何；同一目标内再变化的尺寸只记录。新目标的比例与已下发几何相同就沿用旧几何，
 * 比例不同才重设一次。Surface 挂载后按本目标的尺寸再下发一次；挂载时本目标尺寸未到，就等它到了再下发。
 * 状态只在下面这些同步方法里读写。
 */
internal class VideoViewport {

    private var size: VideoDisplaySize? = null

    /** 本目标的尺寸已经读到；新目标开始加载时复位。 */
    private var targetSizeKnown = false

    /** 播放核心当前使用的几何；还没下发过时为 null。 */
    private var issuedSize: VideoDisplaySize? = null

    /** 本目标的唯一一次下发判定已经做过。 */
    private var issuedInTarget = false

    /** Surface 挂载时本目标尺寸未到：尺寸到了要补写一次，不受比例相同约束。 */
    private var writeOnNextSize = false

    /** 新目标开始加载：本目标的尺寸还没到，下发判定复位；已下发几何留到本次重配再比。 */
    @Synchronized
    fun beginSession() {
        targetSizeKnown = false
        issuedInTarget = false
    }

    /**
     * 重配后读到的显示尺寸：文件标识与本次加载目标一致、两个分量都为正才采纳。
     * 返回采纳的尺寸与本次是否要下发几何；归属不符、尺寸非正或没有加载目标时返回 null。
     */
    @Synchronized
    fun onVideoReconfigured(path: String?, target: String?, width: Int, height: Int): VideoViewportRead? {
        if (!isTargetPath(target, path)) return null
        if (width <= 0 || height <= 0) return null
        val next = VideoDisplaySize(width, height)
        size = next
        targetSizeKnown = true
        val issue = when {
            // 挂载时尺寸未到：新几何已经重置过，这一次必须补写。
            writeOnNextSize -> true
            issuedInTarget -> false
            // 本目标只判定一次：比例相同沿用旧几何，比例不同才重设。
            else -> !sameAspectRatio(next, issuedSize)
        }
        writeOnNextSize = false
        issuedInTarget = true
        if (issue) issuedSize = next
        return VideoViewportRead(next, issue)
    }

    /** Surface 挂载之后要下发的尺寸：本目标尺寸未到时不下发、不占额度，等尺寸到了再写。 */
    @Synchronized
    fun onSurfaceMounted(): VideoDisplaySize? {
        if (!targetSizeKnown) {
            writeOnNextSize = true
            return null
        }
        val current = size ?: return null
        issuedInTarget = true
        issuedSize = current
        return current
    }

    /** 两个尺寸的比例是否相同：交叉相乘，避免浮点比较误判。 */
    private fun sameAspectRatio(size: VideoDisplaySize, issued: VideoDisplaySize?): Boolean =
        issued != null &&
            size.width.toLong() * issued.height == issued.width.toLong() * size.height
}
