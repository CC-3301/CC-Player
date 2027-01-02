package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.playback.LoopMode
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.PlaybackProgress
import com.cc3301.ccplayer.playback.SleepTimerOption
import com.cc3301.ccplayer.settings.OrientationMode

/**
 * 播放页的动作接口：每个动作一个方法，不装数据，只放用户动作。
 */
interface PlayerActions {
    fun playPause()

    fun previous()

    fun next()

    fun seekPreview(positionMillis: Long, requestSeek: Boolean)

    fun seekCommit()

    /** 双击三分区的快退/快进：返回夹取后的实际位移，时长未知时不动作。 */
    fun seekBy(deltaMillis: Long): Long

    fun seekStep(deltaMillis: Long): Long?

    fun seekHeartbeat()

    fun selectPlaylistItem(media: MediaFile)

    fun selectDecodeMode(mode: DecodeMode)

    fun selectLoopMode(mode: LoopMode)

    fun selectOrientationMode(mode: OrientationMode)

    fun toggleAutoPlayNext()

    fun selectSleepTimer(option: SleepTimerOption)

    fun cancelSleepTimer()

    fun selectSubtitle(item: SubtitleMenuItem)

    fun toggleRotation()

    /** 进入小窗播放（画中画）。 */
    fun enterPictureInPicture()

    /** 顶栏返回：准备期撤回打开，其余结束播放或按返回规则处理。 */
    fun back()
}

/**
 * 动作适配器：宿主在这一处接入播放控制层与自身动作，界面只调 [PlayerActions]。
 *
 * 转发控制层的动作在这里逐个转到控制层；新增一个动作改接口与本类两处。
 */
class PlayerActionsAdapter(
    /** 播放控制层能力；播放会话已断开时为空。 */
    private val controller: () -> PlaybackController?,
    /** 当前播放位置与时长：取会话事实，不另读控制层。 */
    private val progress: () -> PlaybackProgress,
    /** 动作没有执行时的诊断。 */
    private val onDiagnostic: (String) -> Unit,
    private val onSelectOrientationMode: (OrientationMode) -> Unit,
    private val onToggleAutoPlayNext: () -> Unit,
    private val onToggleRotation: () -> Unit,
    private val onEnterPictureInPicture: () -> Unit,
    private val onBack: () -> Unit,
) : PlayerActions {
    override fun playPause() {
        controller()?.togglePlayPause() ?: onDiagnostic("播放键未执行: 播放会话已断开")
    }

    override fun previous() {
        controller()?.previous() ?: onDiagnostic("上一集未执行: 播放会话已断开")
    }

    override fun next() {
        controller()?.next() ?: onDiagnostic("下一集未执行: 播放会话已断开")
    }

    override fun seekPreview(positionMillis: Long, requestSeek: Boolean) {
        controller()?.updateSeekPreview(positionMillis, requestSeek)
    }

    override fun seekCommit() {
        controller()?.commitSeekPreview()
    }

    override fun seekBy(deltaMillis: Long): Long {
        val control = controller() ?: return 0L
        val current = progress()
        val target = relativeSeekTarget(
            positionMillis = current.positionMillis,
            durationMillis = current.durationMillis,
            deltaMillis = deltaMillis,
        ) ?: return 0L
        control.seekTo(target.targetMillis)
        return target.deltaMillis
    }

    override fun seekStep(deltaMillis: Long): Long? = controller()?.updateSeekPreviewBy(deltaMillis)

    override fun seekHeartbeat() {
        controller()?.seekPreviewHeartbeat()
    }

    override fun selectPlaylistItem(media: MediaFile) {
        controller()?.play(media)
    }

    override fun selectDecodeMode(mode: DecodeMode) {
        controller()?.setDecodeMode(mode)
    }

    override fun selectLoopMode(mode: LoopMode) {
        controller()?.setLoopMode(mode)
    }

    override fun selectOrientationMode(mode: OrientationMode) = onSelectOrientationMode(mode)

    override fun toggleAutoPlayNext() = onToggleAutoPlayNext()

    override fun selectSleepTimer(option: SleepTimerOption) {
        controller()?.startSleepTimer(option)
    }

    override fun cancelSleepTimer() {
        controller()?.cancelSleepTimer()
    }

    override fun selectSubtitle(item: SubtitleMenuItem) {
        val control = controller() ?: return
        when (item) {
            is SubtitleMenuItem.Embedded -> control.selectEmbeddedSubtitle(item.trackId)
            is SubtitleMenuItem.External -> control.selectExternalSubtitle(item.location)
            is SubtitleMenuItem.Off -> control.disableSubtitles()
        }
    }

    override fun toggleRotation() = onToggleRotation()

    override fun enterPictureInPicture() = onEnterPictureInPicture()

    override fun back() = onBack()
}

/** 播放页的接入口：宿主与平台接入点。 */
class PlayerScreenAccess(
    val surfaceCallback: MpvTextureView.Callback,
    val levelControls: PlayerLevelControls,
    /** 画面摆放的输入事实：视频区容器尺寸（像素）与是否还在等屏幕转向视频方向。 */
    val onPicturePlacementFacts: (Int, Int, Boolean) -> Unit,
)
