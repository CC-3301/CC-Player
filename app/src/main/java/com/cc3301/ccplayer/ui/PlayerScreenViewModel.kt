package com.cc3301.ccplayer.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.playback.PicturePlacement
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.PlaybackFailure
import com.cc3301.ccplayer.playback.PlaybackProgress
import com.cc3301.ccplayer.playback.PlaybackState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 播放页的状态持有者：挂上播放控制层，由 [PlayerScreenFactsAssembly] 收成一份事实快照，
 * 再组装会话事实、内容与播放页阶段。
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

    /** 控制层事实快照：界面读取与 Compose 重组都观察这一份。 */
    private var facts by mutableStateOf(PlayerScreenFacts())

    /** 播放页是否显示：配置变更重建后界面重建、ViewModel 存活，仍停在播放页。 */
    var playerVisible by mutableStateOf(false)

    /** 播放页视图是否常驻：离开播放页继续播放时保留视图，只隐藏；结束播放时置回 false。 */
    var playerPageRetained by mutableStateOf(false)

    /** 通知卡片入口判定要等服务连上：冷启动时播放服务可能还没连上，先用它记着。 */
    var notificationOpenPending: Boolean = false

    private val _failures = MutableSharedFlow<PlaybackFailure>(extraBufferCapacity = 8)

    /** 控制层是否在切集。 */
    val switching: Boolean get() = facts.switching

    /** 控制层是否在恢复原片。 */
    val restoring: Boolean get() = facts.restoring

    /** 当前播放状态。 */
    val playbackState: PlaybackState get() = facts.playbackState

    /** 当前播放位置与时长。 */
    val progress: PlaybackProgress get() = facts.progress

    /** 最近一次播放是否以失败收尾。 */
    val playbackFailed: Boolean get() = facts.playbackFailed

    /** 当前目标条目；没有条目时为 null。 */
    val currentMedia: MediaFile? get() = facts.currentMedia

    /** 画面摆放结论：屏幕上该显示什么、视图矩形与是否铺黑。 */
    val picturePlacement: PicturePlacement get() = facts.picturePlacement

    /** 当前加载目标有没有视频轨：没有视频轨的条目按屏幕方向档处理。 */
    val targetHasVideo: Boolean get() = facts.targetHasVideo

    /** 载体已有帧的作废次数：屏上没有可显示画面时递增，界面据此让载体忘掉已有帧。 */
    val frameDiscards: Long get() = facts.frameDiscards

    /** 播放核心重设视口的次数；界面据此让画面载体先藏起旧几何那一帧。 */
    val viewportGeometrySets: Long get() = facts.viewportGeometrySets

    /** 加载失败事件：界面按它提示，并决定首次加载失败是否退回浏览页。 */
    val failures: SharedFlow<PlaybackFailure> = _failures.asSharedFlow()

    /** 挂上播放控制层并开始收集；同一条控制层重复挂载不重复收集。 */
    fun attach(controller: PlaybackController) {
        if (this.controller === controller && collection?.isActive == true) return
        detach()
        this.controller = controller
        val assembly = PlayerScreenFactsAssembly(controller)
        facts = assembly.facts.value
        collection = viewModelScope.launch {
            assembly.start(this)
            launch { assembly.facts.collect { value -> facts = value } }
            launch { controller.playbackFailures.collect { value -> _failures.tryEmit(value) } }
        }
    }

    /** 离开播放页：停止收集并清空播放事实；播放页显示状态不在这里清，离开与结束播放各自置位。 */
    fun detach() {
        collection?.cancel()
        collection = null
        controller = null
        facts = PlayerScreenFacts()
    }

    /**
     * 组装加载事实：阶段、缓冲与「打开是否已被控制层接手」由同一处派生，
     * 界面显示、控件可用性与返回决策共用同一份。
     */
    fun loading(
        playbackState: PlaybackState = facts.playbackState,
        switching: Boolean = facts.switching,
        restoring: Boolean = facts.restoring,
    ): PlayerLoadingFacts = facts.loading(
        entryPhase = handover.phase,
        preparesInPage = handover.preparesInPage,
        playbackState = playbackState,
        switching = switching,
        restoring = restoring,
    )

    /**
     * 组装当前会话事实：入口阶段来自打开交接，方向与连播按当帧取值传入，其余取自事实快照。
     */
    fun session(host: PlayerHostMenuFacts): PlayerScreenState = facts.session(
        entryPhase = handover.phase,
        preparesInPage = handover.preparesInPage,
        host = host,
    )

    /** 组装当前内容；封面由界面按目标缓存取出。 */
    fun content(coverFile: File?): PlayerScreenContent = facts.withCover(coverFile)
}
