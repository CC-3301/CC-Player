package com.cc3301.ccplayer.playback

import android.view.Surface

/**
 * 播放引擎接缝：控制层只依赖本接口，mpv 调用由 [MpvPlaybackEngine] 实现，测试用假实现驱动。
 */
interface PlaybackEngine {

    fun setListener(listener: Listener)

    /**
     * 打开媒体；[paused] 为真时新文件加载后保持暂停，等控制层放行才出声。
     * [startPositionMillis] 为正时从该位置打开，首帧就是目标位置的画面。
     * 每次开始都显式设置暂停状态，避免上一次会话的暂停残留。
     * 返回本次加载的代际序号；后续加载回调带上同一序号，控制层据此丢弃迟到的旧事件。
     */
    fun start(url: String, paused: Boolean = false, startPositionMillis: Long = 0): Int

    fun pause()

    fun resume()

    fun stop()

    /**
     * 丢弃所有在途加载代际。加载看护判超时后，在途加载可能永远不会再产生事件，
     * 恢复原片前必须先丢掉它，否则恢复的 FILE_LOADED 会配到旧代际。
     */
    fun discardInFlightLoads()

    /**
     * 跳到指定播放位置，单位毫秒。
     * 返回本次 seek 的凭据：seekId 认这一跳的身份，serial 认它在本次加载内的命令序号。
     * 这一跳被合并进待执行槽时返回的仍是它自己的凭据。
     * 队列归引擎所有：恒为「1 执行 + 1 待执行」，在途期间新目标只覆盖待执行目标；
     * 在途这一跳执行完（收到回执或超时）后立即补发。
     */
    fun seekTo(positionMillis: Long): SeekRequest

    /**
     * 预览跳到指定播放位置，单位毫秒。
     * 仍在执行的那一跳就被改成这个目标并重新下发，旧序号的回执被丢弃，队列里只留当前最后目标；
     * 返回的凭据属于那一跳（seekId 不变），落定仍按它认。重新下发会换新序号，
     * 凭据里的 serial 是改写前那次下发用的。没有可改写的预览在途时按新的一跳入队。
     */
    fun previewSeekTo(positionMillis: Long): SeekRequest

    /**
     * 一次 seek 的下发凭据。
     * [seekId] 是这一跳的身份：进程内单调递增且永不复用，加载归零也不影响它；
     * 被合并进待执行槽时返回的仍是它自己的 seekId，[Listener.onSeekExecuted] 带上同一个身份。
     * [serial] 是本次加载内的命令序号：加载换代从 1 重新计数，ready 带回同一个序号，加载就绪按它认。
     */
    class SeekRequest(val seekId: Long, val serial: Int)

    /** 从当前位置起对音频输出做淡入，时长 [durationMillis]；画面不受影响。 */
    fun fadeInAudio(durationMillis: Long)

    /** 静音或恢复音频输出；画面不受影响。 */
    fun setAudioMuted(muted: Boolean)

    /** 设置本次会话的解码模式。 */
    fun setDecodeMode(mode: DecodeMode)

    /** 当前媒体的内嵌字幕轨道；没有媒体或没有内嵌字幕时为空。 */
    fun embeddedSubtitleTracks(): List<SubtitleTrack>

    /** 把外挂字幕加载进轨道列表；不改变当前显示的哪一路。 */
    fun addExternalSubtitle(location: String)

    /** 显示内嵌字幕轨道 [trackId]；外挂字幕随之停显。 */
    fun selectEmbeddedSubtitle(trackId: Int)

    /** 显示已加载的外挂字幕 [location]；内嵌字幕随之停显。 */
    fun selectExternalSubtitle(location: String)

    /** 关闭字幕显示。 */
    fun disableSubtitles()

    /**
     * 把画面接到视图的 Surface 上；不开启视频输出。
     * [viewWidth]/[viewHeight] 是画面视图矩形的像素尺寸，窗口尺寸按它下发一次。
     * Surface 已失效或引擎已释放时返回 false，此时没有挂上任何东西。
     */
    fun attachSurface(surface: Surface, viewWidth: Int, viewHeight: Int): Boolean

    /**
     * 画面视图矩形（像素）变化：窗口几何按新矩形重设，写入新尺寸。
     * 尺寸与已下发相同或 Surface 未挂载时不写。
     */
    fun setSurfaceSize(width: Int, height: Int)

    /**
     * 开启视频输出。由挂载恢复在视频输出线程上、确认 Surface 仍挂载后调用，
     * 顺序固定为挂载 Surface、设视口、开窗口、恢复视频输出。
     */
    fun startVideoOutput()

    /** 视频输出翻转：把 VO 置空后立即恢复，用于挂载后仍等不到新帧。 */
    fun flipVideoOutput()

    /**
     * 位置中性的精确刷新：让播放核心按当前位置重解一帧，不改变播放位置。
     * 暂停态 Surface 重挂时，以刷新自己的 PLAYBACK_RESTART（帧上屏回执）作为撤黑判据，仅暂停态重挂生效（ADR-0026）。
     */
    fun refreshFrame()

    /**
     * 重新等下一个新帧上屏的回报：回前台播放态撤掉旧画面后，用它等真正的新帧。
     * 不 seek、不改播放位置，也不碰音频。
     */
    fun awaitFramePresentation()

    /**
     * 关闭视频轨只保留音频，或重新选回视频轨。
     * 只改轨道选择：Surface 与视频输出都保持原样。
     */
    fun setVideoTrackEnabled(enabled: Boolean)

    /** 按百分比设置音频输出音量（0–100）；只用于音频焦点暂降与恢复。 */
    fun setVolumePercent(percent: Int)

    fun detachSurface()

    /** 释放引擎持有的全部原生资源。 */
    fun release()

    /** 引擎向控制层上报的播放事件。 */
    interface Listener {
        /**
         * 媒体文件已打开，轨道信息可用；首帧可能还没画出来。
         * [targetUrl] 与 [loadToken] 标识本次加载，[hasVideo] 表示是否有视频轨（纯音频没有新视频帧）。
         */
        fun onMediaLoaded(targetUrl: String?, loadToken: Int, hasVideo: Boolean)

        /**
         * 首帧已可显示。[needsFrameConfirmation] 为真表示信号本身不能证明画面已上屏
         * （视频链重配，或暂停态下的 PLAYBACK_RESTART），控制层要等到真正出帧后再算就绪。
         * 暂停态 Surface 重挂的刷新回执不走这条：它由 [onFramePresented] 上报。
         * [targetUrl] 是本次加载的目标，控制层据此丢弃取消/恢复之后迟到的 ready。
         * [seekSerial] 是这条信号所在的加载内的 seek 序号，本代还没有 seek 时为 0；
         * 加载就绪按它判断续播 seek 是否已经过去，落定认的是 [onSeekExecuted] 带回来的身份。
         * [loadToken] 是产生该信号的那次加载，控制层据此丢弃同 URL 重载后的迟到事件。
         * seek 后引擎会再次上报 PLAYBACK_RESTART。
         */
        fun onFirstFrameReady(
            needsFrameConfirmation: Boolean,
            targetUrl: String?,
            seekSerial: Int,
            loadToken: Int,
        )

        /**
         * 一条 seek 已执行完：回报它自己的 seekId 与目标毫秒。
         * 回执到达与在途超时都上报；控制层只按 seekId 认自己那一跳，不按目标毫秒。
         */
        fun onSeekExecuted(seekId: Long, targetMillis: Long)

        /**
         * 收到任一加载相关事件。控制层在切集期间用它把等新帧窗口清零，
         * 并用 [activity] 与 [loadToken] 区分真实加载活动与自身 resume 的回声。
         */
        fun onLoadActivity(activity: LoadActivity, loadToken: Int?)

        /**
         * 新画面已真正输出到 Surface。
         * 播放态只认播放位置前进；暂停态 Surface 重挂时认那次位置中性刷新自己的
         * PLAYBACK_RESTART（seek 后重播回执）作为撤黑判据，由引擎上报一次；该回执是代理信号，真机待验。
         * [loadToken] 标识产生它的加载。
         */
        fun onFramePresented(loadToken: Int)

        /** 暂停状态变化。 */
        fun onPauseChanged(paused: Boolean)

        /** 当前媒体自然播放结束；[loadToken] 标识产生它的加载。被替换或停止产生的结束事件不上报。 */
        fun onPlaybackEnded(loadToken: Int)

        /**
         * 媒体打开失败或播放中出错，按切集失败处理。
         * [loadToken] 标识产生失败的加载，控制层据此丢弃取消或重定向后迟到的旧目标失败；
         * [errorText] 是播放核心给出的错误文本。
         */
        fun onPlaybackFailed(loadToken: Int, errorText: String?)

        /** 播放位置或时长更新，单位毫秒。 */
        fun onPositionChanged(positionMillis: Long, durationMillis: Long)

        /**
         * 视图矩形变化、窗口几何即将重设：屏上已有的帧按旧矩形渲染，不再算作撤黑判据（ADR-0058）。
         * 播放核心随后把新尺寸写进 `android-surface-size`；这条通知排在写入之前，
         * 只有变化之后到达的帧才可能让「画面已就位」成立。
         * [loadToken] 标识产生这次重设的加载。
         */
        fun onViewportGeometrySet(loadToken: Int)

        /**
         * 视频显示尺寸：在视频输出重配后读到的 `video-out-params/dw`、`dh`，已核对归属当前加载；
         * 宽高比按这对像素值推算。
         * [loadToken] 标识产生它的加载，控制层据此丢弃旧目标迟到的尺寸，不拿旧比例重判定方向。
         */
        fun onVideoSizeChanged(width: Int, height: Int, loadToken: Int)
    }
}

/** 加载相关事件的来源；控制层只把它当作活动分类，不依赖 mpv 事件编号。 */
enum class LoadActivity {
    StartFile,
    FileLoaded,
    Seek,
    VideoReconfig,
    AudioReconfig,
    PlaybackRestart,
    EndFile,
}
