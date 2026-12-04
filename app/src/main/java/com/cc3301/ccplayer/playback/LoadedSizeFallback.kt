package com.cc3301.ccplayer.playback

/**
 * 加载完成补报被跳过时的兜底：到期时本次加载还没有过尺寸上报，就按当时缓存补报一次。
 * 排期与投递都由调用方提供，本类不开线程。
 */
internal class LoadedSizeFallback(
    private val schedule: (delayMillis: Long, task: () -> Unit) -> Unit,
    private val onVideoOutput: (task: () -> Unit) -> Unit,
    private val cachedSize: () -> VideoDisplaySize?,
    private val report: (VideoDisplaySize, Int) -> Unit,
) {
    @Volatile
    private var reportedToken = NO_LOAD_TOKEN

    /** 记下这次加载已上报过尺寸，兜底不再补。 */
    fun onSizeReported(loadToken: Int) {
        reportedToken = loadToken
    }

    /** 补报被跳过：到点仍没有过尺寸上报就补报一次。 */
    fun arm(loadToken: Int) {
        schedule(FALLBACK_DELAY_MILLIS) {
            onVideoOutput { reportIfMissing(loadToken) }
        }
    }

    private fun reportIfMissing(loadToken: Int) {
        if (reportedToken == loadToken) return
        val size = cachedSize() ?: return
        report(size, loadToken)
    }

    private companion object {
        /** 兜底等待：判据与播放核心的换算只差一个像素时，最多等这么久。 */
        const val FALLBACK_DELAY_MILLIS = 300L
    }
}
