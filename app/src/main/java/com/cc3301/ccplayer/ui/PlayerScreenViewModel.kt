package com.cc3301.ccplayer.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.MediaKind
import com.cc3301.ccplayer.library.mediaKindOf
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.PlaybackFailure
import com.cc3301.ccplayer.playback.PlaybackProgress
import com.cc3301.ccplayer.playback.PicturePlacement
import com.cc3301.ccplayer.playback.PlaybackState
import com.cc3301.ccplayer.playback.SeekSettlement
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 播放页的状态持有者：收集播放控制层的事实，组装会话事实、内容与播放页阶段。
 *
 * 播放会话开始时挂上播放控制层，会话结束时断开并清空；播放页隐藏期间继续收集，
 * 常亮、比例与加载失败提示这些界面副作用依赖同一批结论。
 *
 * 播放页是否显示、播放页视图是否常驻以及打开交接也在这里：界面因配置变更重建时 ViewModel 存活，
 * 重建后仍停在播放页、加载中的打开接着走；进程被回收时 ViewModel 不存活，重开回到浏览界面。
 */
class PlayerScreenViewModel(
    /** 打开交接兜底计时的时间源。 */
    nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
) : ViewModel() {

    /**
     * 打开交接：入口阶段、代际与待起播请求。
     * 界面的准备期布局、返回语义与重建后的起播都从它来。
     */
    val handover = OpeningHandover(nowMillis = nowMillis)

    private var controller: PlaybackController? = null
    private var collection: Job? = null

    private var playbackStateValue by mutableStateOf<PlaybackState>(PlaybackState.Idle)
    private var playPauseIntentPausedValue by mutableStateOf(false)
    private var progressValue by mutableStateOf(PlaybackProgress())
    private var seekPreviewMillisValue by mutableStateOf<Long?>(null)
    private var seekSettlementValue by mutableStateOf<SeekSettlement?>(null)
    private var currentIndexValue by mutableStateOf(-1)
    private var picturePlacementValue by mutableStateOf(PicturePlacement())
    private var quietBlackValue by mutableStateOf(false)
    private var targetHasVideoValue by mutableStateOf(true)
    private var frameDiscardsValue by mutableStateOf(0L)
    private var viewportGeometrySetsValue by mutableStateOf(0L)
    private var menuFacts by mutableStateOf(PlayerMenuFacts())
    private var contentState by mutableStateOf(PlayerScreenContent())
    private var switchingValue by mutableStateOf(false)
    private var restoringValue by mutableStateOf(false)
    private var engineBuffering by mutableStateOf(false)
    private var failed by mutableStateOf(false)

    /** 播放页是否显示：配置变更重建后界面重建、ViewModel 存活，仍停在播放页。 */
    var playerVisible by mutableStateOf(false)

    /** 播放页视图是否常驻：离开播放页继续播放时保留视图，只隐藏；结束播放时置回 false。 */
    var playerPageRetained by mutableStateOf(false)

    private val _failures = MutableSharedFlow<PlaybackFailure>(extraBufferCapacity = 8)

    /** 控制层是否在切集。 */
    val switching: Boolean get() = switchingValue

    /** 控制层是否在恢复原片。 */
    val restoring: Boolean get() = restoringValue

    /** 当前播放状态。 */
    val playbackState: PlaybackState get() = playbackStateValue

    /** 当前播放位置与时长。 */
    val progress: PlaybackProgress get() = progressValue

    /** 最近一次播放是否以失败收尾。 */
    val playbackFailed: Boolean get() = failed

    /** 当前目标条目；没有条目时为 null。 */
    val currentMedia: MediaFile? get() = contentState.playlist.getOrNull(currentIndexValue)

    /** 画面摆放结论：屏幕上该显示什么、视图矩形与是否铺黑。 */
    val picturePlacement: PicturePlacement get() = picturePlacementValue

    /** 当前加载目标有没有视频轨：没有视频轨的条目按屏幕方向档处理。 */
    val targetHasVideo: Boolean get() = targetHasVideoValue

    /** 载体已有帧的作废次数：屏上没有可显示画面时递增，界面据此让载体忘掉已有帧。 */
    val frameDiscards: Long get() = frameDiscardsValue

    /** 播放核心重设视口的次数；界面据此让画面载体先藏起旧几何那一帧。 */
    val viewportGeometrySets: Long get() = viewportGeometrySetsValue

    /** 加载失败事件：界面按它提示，并决定首次加载失败是否退回浏览页。 */
    val failures: SharedFlow<PlaybackFailure> = _failures.asSharedFlow()

    /** 挂上播放控制层并开始收集；同一条控制层重复挂载不重复收集。 */
    fun attach(controller: PlaybackController) {
        if (this.controller === controller && collection?.isActive == true) return
        detach()
        this.controller = controller
        sync(controller)
        collection = viewModelScope.launch {
            launch { controller.state.collect { value -> playbackStateValue = value } }
            launch {
                controller.playPauseIntentPaused.collect { value -> playPauseIntentPausedValue = value }
            }
            launch { controller.progress.collect { value -> progressValue = value } }
            launch { controller.seekPreviewMillis.collect { value -> seekPreviewMillisValue = value } }
            launch { controller.seekSettlement.collect { value -> seekSettlementValue = value } }
            launch { controller.playlist.collect { value -> contentState = contentState.copy(playlist = value) } }
            launch { controller.currentIndex.collect { value -> currentIndexValue = value } }
            launch { controller.decodeMode.collect { value -> menuFacts = menuFacts.copy(decodeMode = value) } }
            launch { controller.loopMode.collect { value -> menuFacts = menuFacts.copy(loopMode = value) } }
            launch {
                controller.sleepTimerState.collect { value ->
                    menuFacts = menuFacts.copy(sleepTimerState = value)
                }
            }
            launch {
                controller.sleepTimerOption.collect { value ->
                    menuFacts = menuFacts.copy(sleepTimerOption = value)
                }
            }
            launch {
                controller.subtitleSelection.collect { value ->
                    menuFacts = menuFacts.copy(subtitleSelection = value)
                }
            }
            launch { controller.switching.collect { value -> switchingValue = value } }
            launch { controller.restoring.collect { value -> restoringValue = value } }
            launch { controller.buffering.collect { value -> engineBuffering = value } }
            launch { controller.playbackFailed.collect { value -> failed = value } }
            launch { controller.playbackFailures.collect { value -> _failures.tryEmit(value) } }
            launch { controller.picturePlacement.collect { value -> picturePlacementValue = value } }
            launch { controller.quietBlack.collect { value -> quietBlackValue = value } }
            launch { controller.targetHasVideo.collect { value -> targetHasVideoValue = value } }
            launch { controller.frameDiscards.collect { value -> frameDiscardsValue = value } }
            launch { controller.viewportGeometrySets.collect { value -> viewportGeometrySetsValue = value } }
            launch {
                controller.subtitleTracks.collect { value ->
                    contentState = contentState.copy(subtitleTracks = value)
                }
            }
            launch {
                controller.externalSubtitles.collect { value ->
                    contentState = contentState.copy(externalSubtitles = value)
                }
            }
        }
    }

    /** 离开播放页：停止收集并清空播放事实；播放页显示状态不在这里清，离开与结束播放各自置位。 */
    fun detach() {
        collection?.cancel()
        collection = null
        controller = null
        playbackStateValue = PlaybackState.Idle
        playPauseIntentPausedValue = false
        progressValue = PlaybackProgress()
        seekPreviewMillisValue = null
        seekSettlementValue = null
        currentIndexValue = -1
        picturePlacementValue = PicturePlacement()
        quietBlackValue = false
        targetHasVideoValue = true
        frameDiscardsValue = 0
        viewportGeometrySetsValue = 0
        menuFacts = PlayerMenuFacts()
        contentState = PlayerScreenContent()
        switchingValue = false
        restoringValue = false
        engineBuffering = false
        failed = false
    }

    /**
     * 组装加载事实：阶段、缓冲与「打开是否已被控制层接手」由同一处派生，
     * 界面显示、控件可用性与返回决策共用同一份。
     */
    fun loading(
        playbackState: PlaybackState = playbackStateValue,
        switching: Boolean = switchingValue,
        restoring: Boolean = restoringValue,
    ): PlayerLoadingFacts = playerScreenLoading(
        PlayerScreenLoadFacts(
            entryPhase = handover.phase,
            preparesInPage = handover.preparesInPage,
            playbackState = playbackState,
            switching = switching,
            restoring = restoring,
            controllerBuffering = engineBuffering,
        ),
    )

    /**
     * 组装当前会话事实：入口阶段来自打开交接，方向与连播按当帧取值传入，其余取自这里收集的取值。
     */
    fun session(host: PlayerHostMenuFacts): PlayerScreenState {
        val media = currentMedia
        return PlayerScreenState(
            progress = PlayerProgressFacts(
                playPauseIntentPaused = playPauseIntentPausedValue,
                playing = playbackStateValue == PlaybackState.Playing,
                progress = progressValue,
                seekPreviewMillis = seekPreviewMillisValue,
                seekSettlement = seekSettlementValue,
                currentIndex = currentIndexValue,
                picturePlacement = picturePlacementValue,
                quietBlack = quietBlackValue,
                audioTarget = media != null && mediaKindOf(media.name) == MediaKind.Audio,
            ),
            loading = loading(),
            menu = menuFacts.copy(host = host),
        )
    }

    /** 组装当前内容；封面由界面按目标缓存取出。 */
    fun content(coverFile: File?): PlayerScreenContent = contentState.copy(coverFile = coverFile)

    private fun sync(controller: PlaybackController) {
        playbackStateValue = controller.state.value
        playPauseIntentPausedValue = controller.playPauseIntentPaused.value
        progressValue = controller.progress.value
        seekPreviewMillisValue = controller.seekPreviewMillis.value
        seekSettlementValue = controller.seekSettlement.value
        currentIndexValue = controller.currentIndex.value
        picturePlacementValue = controller.picturePlacement.value
        quietBlackValue = controller.quietBlack.value
        targetHasVideoValue = controller.targetHasVideo.value
        frameDiscardsValue = controller.frameDiscards.value
        viewportGeometrySetsValue = controller.viewportGeometrySets.value
        menuFacts = menuFacts.copy(
            decodeMode = controller.decodeMode.value,
            loopMode = controller.loopMode.value,
            sleepTimerState = controller.sleepTimerState.value,
            sleepTimerOption = controller.sleepTimerOption.value,
            subtitleSelection = controller.subtitleSelection.value,
        )
        contentState = PlayerScreenContent(
            playlist = controller.playlist.value,
            subtitleTracks = controller.subtitleTracks.value,
            externalSubtitles = controller.externalSubtitles.value,
        )
        switchingValue = controller.switching.value
        restoringValue = controller.restoring.value
        engineBuffering = controller.buffering.value
        failed = controller.playbackFailed.value
    }
}
