package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.playback.LoopMode
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.SleepTimerOption
import com.cc3301.ccplayer.settings.OrientationMode

/**
 * 播放页的动作接口：每个动作一个方法，不装数据。
 *
 * 播放控制层能力由宿主在一处接入；只转控制层的动作在这里给出默认实现，
 * 其余动作由宿主实现。新增控制层动作只改这一个接口。
 */
interface PlayerActions {
    /** 播放控制层能力；播放会话已断开时为空。 */
    val controller: PlaybackController?

    /** 动作没有执行时记一条诊断：只有播放会话断开这一种情况。 */
    fun reportUnavailable(action: String)

    fun playPause() {
        controller?.togglePlayPause() ?: reportUnavailable("播放键")
    }

    fun previous() {
        controller?.previous() ?: reportUnavailable("上一集")
    }

    fun next() {
        controller?.next() ?: reportUnavailable("下一集")
    }

    fun seekPreview(positionMillis: Long, requestSeek: Boolean) {
        controller?.updateSeekPreview(positionMillis, requestSeek)
    }

    fun seekCommit() {
        controller?.commitSeekPreview()
    }

    /** 双击三分区的快退/快进：返回夹取后的实际位移，时长未知时不动作。 */
    fun seekBy(deltaMillis: Long): Long {
        val control = controller ?: return 0L
        val target = relativeSeekTarget(
            positionMillis = control.progress.value.positionMillis,
            durationMillis = control.progress.value.durationMillis,
            deltaMillis = deltaMillis,
        ) ?: return 0L
        control.seekTo(target.targetMillis)
        return target.deltaMillis
    }

    fun seekStep(deltaMillis: Long): Long? = controller?.updateSeekPreviewBy(deltaMillis)

    fun seekHeartbeat() {
        controller?.seekPreviewHeartbeat()
    }

    fun selectPlaylistItem(media: MediaFile) {
        controller?.play(media)
    }

    fun selectDecodeMode(mode: DecodeMode) {
        controller?.setDecodeMode(mode)
    }

    fun selectLoopMode(mode: LoopMode) {
        controller?.setLoopMode(mode)
    }

    fun selectOrientationMode(mode: OrientationMode)

    fun toggleAutoPlayNext()

    fun selectSleepTimer(option: SleepTimerOption) {
        controller?.startSleepTimer(option)
    }

    fun cancelSleepTimer() {
        controller?.cancelSleepTimer()
    }

    fun selectSubtitle(item: SubtitleMenuItem) {
        val control = controller ?: return
        when (item) {
            is SubtitleMenuItem.Embedded -> control.selectEmbeddedSubtitle(item.trackId)
            is SubtitleMenuItem.External -> control.selectExternalSubtitle(item.location)
            is SubtitleMenuItem.Off -> control.disableSubtitles()
        }
    }

    fun toggleRotation()

    /** 顶栏返回：准备期撤回打开，其余结束播放或按返回规则处理。 */
    fun back()
}

/** 播放页的接入口：宿主与平台接入点。 */
class PlayerScreenAccess(
    val surfaceCallback: MpvTextureView.Callback,
    val levelControls: PlayerLevelControls,
    /** 视频区容器尺寸变了，单位像素；画面视图矩形随比例变化不算。 */
    val onPictureContainerResized: (Int, Int) -> Unit,
    /** 首次撤黑是否还在等屏幕转向视频方向。 */
    val onOrientationWaitChanged: (Boolean) -> Unit,
)
