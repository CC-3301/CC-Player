package com.cc3301.ccplayer.playback

import android.view.Surface

/**
 * Surface 会话：把 Surface 回调与播放服务连接转成挂载恢复要的生命周期事件。
 *
 * 只做 Android 与宿主生命周期 adapter：Surface 就绪时报告挂载，Surface 真正销毁时报告分离；
 * Activity 的停止与恢复（窗口不可见）不拆不挂。挂载、输出顺序与可渲染事实归挂载恢复，
 * 这里只保留当前 Surface 与它的有效性。挂载与分离幂等，可重复、可乱序。
 * 播放服务重新连上时，先把画面载体当前的缓冲钉住事实交给播放核心，再补挂存活的 Surface：
 * 引擎被替换后钉住事实归零，视口要等这份当前事实到了才下发。
 */
class SurfaceSession(
    private val attach: (Surface) -> Unit,
    private val detach: () -> Unit,
    /** 画面载体当前的缓冲钉住尺寸；纹理不在或视频显示尺寸未知时为空。 */
    private val currentPinnedSize: () -> VideoDisplaySize?,
    /** 把当前钉住事实交给播放核心；为空表示没有钉住的缓冲。 */
    private val reportPinnedSize: (VideoDisplaySize?) -> Unit,
    private val isValid: (Surface) -> Boolean = { it.isValid },
) {

    private var surface: Surface? = null

    /** 当前是否有可挂载且有效的 Surface。 */
    val hasSurface: Boolean get() = surface?.let(isValid) == true

    fun onSurfaceCreated(surface: Surface) {
        this.surface = surface
        attachCurrent()
    }

    /**
     * Surface 真正销毁：报告分离。窗口不可见不会走到这里，
     * 画面载体由应用进程持有，系统不会因为窗口不可见而释放它。
     */
    fun onSurfaceDestroyed() {
        surface = null
        detach()
    }

    /** 播放服务重新连上时调用：先补报画面载体当前的钉住事实，再补挂保存的 Surface。 */
    fun onEngineAvailable() {
        reportPinnedSize(currentPinnedSize())
        attachCurrent()
    }

    fun release() {
        surface = null
        detach()
    }

    private fun attachCurrent() {
        val target = surface?.takeIf(isValid) ?: return
        attach(target)
    }
}
