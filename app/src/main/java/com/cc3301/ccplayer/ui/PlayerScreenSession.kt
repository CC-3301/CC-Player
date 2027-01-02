package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.playback.LoopMode
import com.cc3301.ccplayer.playback.PicturePlacement
import com.cc3301.ccplayer.playback.PlaybackProgress
import com.cc3301.ccplayer.playback.SeekSettlement
import com.cc3301.ccplayer.playback.SleepTimerOption
import com.cc3301.ccplayer.playback.SleepTimerState
import com.cc3301.ccplayer.playback.SubtitleSelection
import com.cc3301.ccplayer.playback.SubtitleTrack
import com.cc3301.ccplayer.settings.OrientationMode
import com.cc3301.ccplayer.settings.SettingsRepository
import java.io.File

/**
 * 播放页会话事实：播放页要显示的全部稳定值，分播放进度、加载阶段、菜单偏好三组。
 * 列表、文件与回调不放进这里，由内容参数与接入口参数另行传入。
 */
data class PlayerScreenState(
    val progress: PlayerProgressFacts = PlayerProgressFacts(),
    val loading: PlayerLoadingFacts = PlayerLoadingFacts(),
    val menu: PlayerMenuFacts = PlayerMenuFacts(),
)

/** 播放进度组：位置、拖动预览、播放意图与屏幕呈现。 */
data class PlayerProgressFacts(
    /** 播放意图：暂停为真。播放/暂停键的图标判它，不判播放状态回声。 */
    val playPauseIntentPaused: Boolean = false,
    /** 播放状态为 Playing：进度条显示据此逐帧外推；暂停与加载时不外推。 */
    val playing: Boolean = false,
    val progress: PlaybackProgress = PlaybackProgress(),
    val seekPreviewMillis: Long? = null,
    val seekSettlement: SeekSettlement? = null,
    /** 当前播放列表位置；没有条目时为 -1。 */
    val currentIndex: Int = -1,
    /** 画面摆放结论：屏幕上该显示什么、视图矩形与黑底都只从这里读。 */
    val picturePlacement: PicturePlacement = PicturePlacement(),
    /** 这次黑屏不显示缓冲提示。 */
    val quietBlack: Boolean = false,
    /** 当前目标是纯音频：只有这类目标使用封面层。 */
    val audioTarget: Boolean = false,
    /** 最近一次播放是否以失败收尾：小窗内据此保留「播放失败」提示。 */
    val playbackFailed: Boolean = false,
)

/** 加载阶段组：播放页阶段、缓冲事实与这次打开是否已被控制层接手。 */
data class PlayerLoadingFacts(
    val phase: PlayerScreenPhase = PlayerScreenPhase.Ready,
    val buffering: Boolean = false,
    /** 这次打开还没被播放控制层接手：准备期界面、撤回与顶栏返回按它判定。 */
    val opening: Boolean = false,
)

/** 菜单偏好组：解码、循环、方向、连播、睡眠定时与字幕选择。 */
data class PlayerMenuFacts(
    val decodeMode: DecodeMode = DecodeMode.Hardware,
    val loopMode: LoopMode = LoopMode.Sequential,
    /** 方向与连播：由宿主按当帧取值传入，不存进 ViewModel。 */
    val host: PlayerHostMenuFacts = PlayerHostMenuFacts(),
    val sleepTimerState: SleepTimerState = SleepTimerState.Off,
    val sleepTimerOption: SleepTimerOption? = null,
    val subtitleSelection: SubtitleSelection = SubtitleSelection.Off,
)

/**
 * 宿主给的方向与连播：方向档位、本次转屏结果、屏幕方向与自动连播。
 *
 * 取值每帧从设置、屏幕方向与本次播放的转屏结果算出，只作会话事实的组装输入：
 * 写进 ViewModel 就成了组合期写状态。新增这类取值改这一组与它唯一的传递处。
 */
data class PlayerHostMenuFacts(
    val orientationMode: OrientationMode = SettingsRepository.DEFAULT_ORIENTATION_MODE,
    val orientationOverride: ScreenOrientation? = null,
    val screenOrientation: ScreenOrientation = ScreenOrientation.Portrait,
    val autoPlayNext: Boolean = SettingsRepository.DEFAULT_AUTO_PLAY_NEXT,
    /** 设备支持画中画且应用未被系统设置禁用。 */
    val pictureInPictureAvailable: Boolean = true,
)

/** 播放页的内容：列表与文件。事实对象不放这些，避免整组事实被判不稳定。 */
data class PlayerScreenContent(
    val playlist: List<MediaFile> = emptyList(),
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val externalSubtitles: List<MediaFile> = emptyList(),
    val coverFile: File? = null,
)
