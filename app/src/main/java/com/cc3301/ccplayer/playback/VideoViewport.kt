package com.cc3301.ccplayer.playback

/** 视频显示尺寸：已按旋转元数据校正的宽高（`video-out-params/dw`、`dh`）。 */
data class VideoDisplaySize(val width: Int, val height: Int) {
    val aspectRatio: Double get() = width.toDouble() / height
}

/**
 * 播放核心视口：当前视频显示尺寸，以及本会话是否已经下发。
 *
 * 尺寸在视频输出重配后成对读入，只认当前加载：mpv 的文件标识与本次加载目标不一致时丢弃。
 * 一个会话最多下发一次；播放中再变化的尺寸只记录。新目标开始加载与 Surface 重挂各重新允许下发一次。
 * 状态回调线程写，视频输出线程读。
 */
internal class VideoViewport {

    /** 重配后读到的一次显示尺寸；[issueViewport] 为真表示本会话还没下发过视口。 */
    data class Read(val size: VideoDisplaySize, val issueViewport: Boolean)

    /** 当前视频显示尺寸；还没读到归属当前加载的尺寸时为 null。 */
    @Volatile
    var size: VideoDisplaySize? = null
        private set

    private var issuedInSession = false

    /** 新目标开始加载：本会话重新允许下发一次，旧尺寸留到新目标重配后再换。 */
    @Synchronized
    fun beginSession() {
        issuedInSession = false
    }

    /**
     * 重配后读到的显示尺寸：文件标识与本次加载目标一致、两个分量都为正才采纳。
     * 返回采纳的尺寸与本次是否要下发视口；归属不符、尺寸非正或没有加载目标时返回 null。
     */
    @Synchronized
    fun onVideoReconfigured(path: String?, target: String?, width: Int, height: Int): Read? {
        if (!isTargetPath(target, path)) return null
        if (width <= 0 || height <= 0) return null
        val next = VideoDisplaySize(width, height)
        size = next
        val issue = !issuedInSession
        if (issue) issuedInSession = true
        return Read(next, issue)
    }

    /** 挂载 Surface 之后要下发的尺寸：本会话重新允许一次，尺寸未知时为 null。 */
    @Synchronized
    fun onSurfaceMounted(): VideoDisplaySize? {
        issuedInSession = false
        val current = size ?: return null
        issuedInSession = true
        return current
    }
}
