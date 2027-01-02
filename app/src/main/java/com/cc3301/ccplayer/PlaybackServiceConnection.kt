package com.cc3301.ccplayer

import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.settings.ResumeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** 连上服务后要下发给播放控制层的设置流。 */
internal data class PlaybackSettingsFlows(
    val autoPlayNext: Flow<Boolean>,
    val resumeMode: Flow<ResumeMode>,
    val decodeMode: Flow<DecodeMode>,
)

/** 一次已连接服务里控制器需要被接上的设置与事实；Activity 用 LocalBinder 适配。 */
internal interface ConnectedPlayback {
    fun setAutoPlayNext(enabled: Boolean)
    fun setResumeMode(mode: ResumeMode)
    fun setDecodeMode(mode: DecodeMode)
    fun setRenderSurfaceAvailable(available: Boolean)
    fun setAppInForeground(foreground: Boolean)
}

/** 播放服务连接 module 的宿主动作：Android 启停 / 绑定与界面侧回调。 */
internal interface PlaybackServiceHost {
    val foreground: Boolean
    val surfaceAvailable: Boolean
    fun startService()
    fun bindService()
    fun unbindService()
    fun stopService()
    fun attachPlayerScreen()
    fun detachPlayerScreen()
    fun clearPlaybackReference()
    fun onEngineAvailable()
    fun resetSurfaceRecovery()
    fun attemptOpenHandover()
}

/**
 * 播放服务连接与控制器接线。
 *
 * 启停与绑定状态在这里；连上后把设置流、播放页事实收集、挂载恢复与前后台同步一次接好；
 * 断开与退服务时按原顺序拆干净。网络字节源出口由播放服务持有，不在这里接。
 */
internal class PlaybackServiceConnection(
    private val host: PlaybackServiceHost,
    private val scope: CoroutineScope,
    private val settings: PlaybackSettingsFlows,
) {
    private var bound = false
    private var connected: ConnectedPlayback? = null
    private var settingsJobs: Job? = null

    /** 进播放页：拉起播放服务并绑定；已绑定时不重复。 */
    fun startAndBind() {
        if (bound) return
        host.startService()
        host.bindService()
        bound = true
    }

    /** 配置变更重建后接回仍在运行的服务：只绑定，不重新拉起。 */
    fun bind() {
        if (bound) return
        host.bindService()
        bound = true
    }

    /** 只解绑界面连接：服务与播放核心留着，等新界面接回。 */
    fun unbind() {
        if (!bound) return
        host.unbindService()
        bound = false
    }

    /** 服务连上：按顺序接上出口、播放页收集、设置下发、挂载与前后台事实，再尝试接手。 */
    fun onConnected(controller: ConnectedPlayback) {
        connected = controller
        host.attachPlayerScreen()
        settingsJobs = scope.launch {
            launch { settings.autoPlayNext.collect { controller.setAutoPlayNext(it) } }
            launch { settings.resumeMode.collect { controller.setResumeMode(it) } }
            launch { settings.decodeMode.collect { controller.setDecodeMode(it) } }
        }
        host.onEngineAvailable()
        controller.setRenderSurfaceAvailable(host.surfaceAvailable)
        controller.setAppInForeground(host.foreground)
        host.attemptOpenHandover()
    }

    /** 服务断开：清掉当前入口、拆掉播放页收集与挂载记录，绑定标记保持原样。 */
    fun onDisconnected() {
        connected = null
        host.detachPlayerScreen()
        host.resetSurfaceRecovery()
    }

    /** 界面只上报前后台，暂停与通知动作由服务内的策略统一决定。 */
    fun setAppInForeground(foreground: Boolean) {
        connected?.setAppInForeground(foreground)
    }

    /** 结束播放会话：停设置下发、拆播放页收集与挂载记录，最后退绑并停服务。 */
    fun stop() {
        settingsJobs?.cancel()
        settingsJobs = null
        host.detachPlayerScreen()
        host.clearPlaybackReference()
        connected = null
        host.resetSurfaceRecovery()
        if (bound) {
            host.unbindService()
            bound = false
            host.stopService()
        }
    }
}
