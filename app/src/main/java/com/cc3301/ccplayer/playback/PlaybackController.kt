package com.cc3301.ccplayer.playback

import android.os.SystemClock
import com.cc3301.ccplayer.diagnostics.DiagnosticsLog
import com.cc3301.ccplayer.diagnostics.NoDiagnosticsLog
import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.MediaSource
import com.cc3301.ccplayer.library.compareNatural
import com.cc3301.ccplayer.progress.MediaProgress
import com.cc3301.ccplayer.progress.PlaybackProgressRepository
import com.cc3301.ccplayer.settings.ResumeMode
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 播放控制层：把播放指令翻译成引擎调用，把引擎回调汇成 [PlaybackState]。
 *
 * 播放列表取自当前目录的媒体文件，恒按名称自然排序（ADR-0007）；上一集/下一集取该序列的相邻项，
 * 与列表视图当前的排序无关。当前媒体播完后按循环模式与自动连播开关决定下一步，
 * 自然播完的下一集与手动切集共用同一切换与就绪判定（ADR-0024）。
 * 循环模式与解码模式的快捷切换只作用于本次会话。
 *
 * 起播位置按 [ResumeMode] 取上次位置或从头；播放中按间隔落进度记录，位置到达时长（播到 100%）时清除记录。
 *
 * 定时暂停按 [SleepTimerOption] 到点暂停，或等当前文件自然播完时暂停（ADR-0015）；定时随会话结束清除。
 *
 * 所有字段只在控制层线程访问：生产环境由 PlaybackService 以 marshalCallbacks 注入回调投递，
 * 引擎事件统一落到 Main，界面调用本来就在 Main，因此无需额外同步。
 */
class PlaybackController(
    private val engine: PlaybackEngine,
    private val progressStore: PlaybackProgressRepository,
    private val scope: CoroutineScope,
    /** 引擎回调来自 mpv 线程；真机上把它们统一投递到控制层所在的线程。 */
    marshalCallbacks: Boolean = false,
    /** 诊断日志出口；默认不写。 */
    private val diagnostics: DiagnosticsLog = NoDiagnosticsLog,
    /** 单调时钟；测试注入虚拟时间，生产用设备开机时间。 */
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    /** 读失败重发前丢弃已建立的字节源，返回是否真的丢弃了；字节源由界面侧持有，绑定后注入。 */
    discardByteSources: suspend () -> Boolean = { false },
    /** 保留集合出口：声明此刻仍需保留的媒体位置；未注入时按没有源可还处理。 */
    retain: (Set<String>) -> Unit = { },
    /**
     * 播放传输失败分类出口：返回该目标最近一次播放读失败的分类，空表示不是传输失败。
     * 由构造方提供且不随界面绑定变化，服务未绑定界面时照样生效。
     */
    private val classifyPlaybackFailure: (String) -> PlaybackTransportFailure?,
) : PlaybackEngine.Listener {

    /** 字节源丢弃出口：服务先构造控制层，界面绑定后再注入。 */
    private var loadSourceDiscard = discardByteSources

    /** 字节源保留集合出口：界面侧当场摘走不在集合里的已就绪源、在后台关闭。 */
    private var sourceRetain = retain

    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /**
     * 片尾事实：已结束、暂停在片尾位置，或打开交接窗口内旧会话自然播完。
     * 返回与入口失败收尾都只认这一处，界面不再自行用状态与进度推算。
     */
    val atEpisodeEnd: Boolean
        get() = _state.value == PlaybackState.Ended ||
            stoppedAtEndOfEpisode() ||
            generation?.handoverEndedAtEpisode == true

    private val playPauseIntent = MutableStateFlow(false)

    /**
     * 播放意图：暂停为真。界面图标与通知栏按钮都判它，不判 [state] 回声。
     * 与 [state] 分开：状态由加载阶段决定，意图只记用户与切集起点要的播放结果。
     */
    val playPauseIntentPaused: StateFlow<Boolean> = playPauseIntent.asStateFlow()

    /** 播放意图的读写口：唯一存储是 [playPauseIntent]，写入即发布。 */
    private var paused: Boolean
        get() = playPauseIntent.value
        set(value) {
            playPauseIntent.value = value
        }

    private val _playlist = MutableStateFlow<List<MediaFile>>(emptyList())
    val playlist: StateFlow<List<MediaFile>> = _playlist.asStateFlow()

    /** 当前播放在 [playlist] 里的下标；没有播放时是 -1。 */
    private val _currentIndex = MutableStateFlow(NO_MEDIA)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _progress = MutableStateFlow(PlaybackProgress())
    val progress: StateFlow<PlaybackProgress> = _progress.asStateFlow()

    /** 拖动进度条时预览的目标位置；不在拖动时为 null。 */
    private val _seekPreviewMillis = MutableStateFlow<Long?>(null)
    val seekPreviewMillis: StateFlow<Long?> = _seekPreviewMillis.asStateFlow()

    /** 最近一次落定 seek 的通知；界面据此只撤掉比它旧的进度保持值。id 只增不清。 */
    private val _seekSettlement = MutableStateFlow<SeekSettlement?>(null)
    val seekSettlement: StateFlow<SeekSettlement?> = _seekSettlement.asStateFlow()

    /** 最后一次下发的预览 seek 目标；松手的落点就是它，不补发。 */
    private var lastPreviewSeekTargetMillis: Long? = null

    /** 最后一次下发的预览 seek 身份；松手的落点认的是这一跳。 */
    private var lastPreviewSeekId: Long? = null

    /** 最后一次已下发的 seek 目标；滚轮连滚在它上面继续累加，不看播放位置是否已经跟上。 */
    private var lastIssuedSeekTargetMillis: Long? = null

    /** 播放核心回报的最后一条本代 seek 身份；落定只按 seekId 确认，不按目标毫秒。 */
    private var lastExecutedSeekId: Long? = null

    /** 已下发、等播放核心回报执行的收尾 seek；执行前进度停在这个目标上。 */
    private var pendingLanding: LandingSeek? = null

    /** 预览或预览落定期间吞掉的引擎暂停回声；落定后按播放意图补一次恢复。 */
    private var ignoredPauseEcho = false

    /** 预览 seek 期间音频已静音；进入预览时置位，恢复只走 [releasePreviewMute]。 */
    private var previewMuted = false

    /** 预览的兜底收尾计时；预览结束时取消。 */
    private var previewEndJob: Job? = null

    /** 正在切集：原视频暂停，画面冻结，等目标就绪后替换；恢复原片期间仍为真。 */
    private val _switching = MutableStateFlow(false)
    val switching: StateFlow<Boolean> = _switching.asStateFlow()

    /** 正在恢复原片：只剩播放/暂停在切集门禁之外额外放行。 */
    private val _restoring = MutableStateFlow(false)
    val restoring: StateFlow<Boolean> = _restoring.asStateFlow()

    /** 缓冲指示是否显示：加载超过 [BUFFER_INDICATOR_DELAY_MILLIS] 仍未就绪时为真。 */
    private val _buffering = MutableStateFlow(false)
    val buffering: StateFlow<Boolean> = _buffering.asStateFlow()

    /**
     * 画面摆放结论：屏幕上该显示什么、视图矩形与是否铺黑都只在这里产出，界面只读。
     *
     * 只有 [settlePresentation] 一个写点，且只在控制层线程调用；容器尺寸变化当场提交几何。
     */
    private val _picturePlacement = MutableStateFlow(PicturePlacement())
    val picturePlacement: StateFlow<PicturePlacement> = _picturePlacement.asStateFlow()
    /** 当前加载目标有没有视频轨：没有视频轨的条目没有视频方向，按屏幕方向档处理。 */
    private val _targetHasVideo = MutableStateFlow(true)
    val targetHasVideo: StateFlow<Boolean> = _targetHasVideo.asStateFlow()
    /** 这次黑屏不显示缓冲提示：后台切集与播放态回前台撤帧。 */
    private val _quietBlack = MutableStateFlow(false)
    val quietBlack: StateFlow<Boolean> = _quietBlack.asStateFlow()
    /**
     * 载体已有帧的作废事实：屏上没有可显示的画面、播放核心重设视口时递增，界面转给画面载体。
     * 载体收到后纹理里那一帧不再算数，要等下一帧才可能重新成立「画面已就位」。
     */
    private val _frameDiscards = MutableStateFlow(0L)
    val frameDiscards: StateFlow<Long> = _frameDiscards.asStateFlow()

    /** 播放核心重设视口：载体要把旧几何那一帧藏起来，等新帧上屏再显示。 */
    private val _viewportGeometrySets = MutableStateFlow(0L)
    val viewportGeometrySets: StateFlow<Long> = _viewportGeometrySets.asStateFlow()

    /**
     * 载体已回报「画面已就位」，但那一刻没有可用比例：帧先到、比例后到。
     * 记下来等比例到达直接采纳，不要求再出一帧；屏上没有画面时随作废一起清掉。
     */
    private var carrierFrameAwaitingAspect = false

    /**
     * 切集期间载体在本次加载确认会出画面之前回报过一帧。
     * 暂停态没有后续帧，确认到达时按本次加载的帧重新判一次；播放态后续还有新帧，
     * 早到的那一帧仍可能是上一条视频残留的缓冲，继续等确认之后到达的帧。
     */
    private var carrierFrameAwaitingOutput = false

    /**
     * 画面载体最近一次回报的布局宽高：比例晚于帧到达时，据此判定那一刻视图矩形是否已按新比例提交。
     * 布局事实只由载体回报，控制层不自己推算视图尺寸。
     */
    private var carrierLaidOutSize: VideoDisplaySize? = null

    /** 打开交接之前那个目标的比例：交接期间不拿它当新目标的比例，取消交接时原样恢复。 */
    private var aspectRatioBeforeHandover: Double? = null

    /**
     * 当前加载代际：目标、令牌、出声归属、屏上画面与就绪证据都只由它持有。
     *
     * 每次新的加载意图（首次、打开、切集、恢复）建立一个代际；改目标与重发沿用同一代际，
     * 只更新代际内部的目标与次数。代际被替换或作废时，它持有的画面、静音与令牌一起失效。
     */
    private var generation: LoadGeneration? = null

    /** 入口分配的代际号：只给失败事件标归属，界面按严格相等丢弃旧会话的失败。 */
    private var entryGeneration = 0

    /** 已下发给引擎的静音状态；只在推导结果变化时写一次。 */
    private var audioMuted = false

    // 以下属性都是当前代际的投影：代际为 null 时读默认值。
    // 代际事实只由它自己的迁移方法修改，控制层只读，不在这里逐字段组装。

    /** 屏幕上停着的是哪一帧；撤旧帧与比例切换都只认它。 */
    private val screenFrame: ScreenFrame
        get() = generation?.screenFrame ?: ScreenFrame.None

    /** 切集起点沿用的旧画面比例；没有沿用旧画面时为空。 */
    private val originAspectRatio: Double?
        get() = generation?.originAspectRatio

    /**
     * 本次加载的目标是否已确认会出画面（收到过重配、首帧信号或引擎回报的出帧）。
     * 载体在它成立之前回报的帧不算归属本次加载：上一条视频残留的缓冲可能在那时上屏。
     * 切集阶段早到的帧先记下，确认成立时再按暂停态判一次。
     */
    private val switchOutputLive: Boolean
        get() = generation?.outputLive ?: false

    /** 片尾恢复就绪后保持黑底，直到播放/暂停、seek、新加载或 stop。 */
    private val holdBlack: Boolean
        get() = generation?.holdBlack ?: false

    /**
     * 黑屏期间不显示缓冲提示：后台切集、播放态回前台撤帧与打开另一个目标这三类黑屏。
     * 出画面、回退原片、新加载与会话结束时清除。
     */
    private val generationQuietBlack: Boolean
        get() = generation?.quietBlack ?: false

    /**
     * 当前是否有可渲染的 Surface。Surface 销毁后为假：
     * 切集以文件加载完成作为就绪，回前台由 Surface 重挂恢复画面。
     */
    private val _renderSurfaceAvailable = MutableStateFlow(true)
    val renderSurfaceAvailable: StateFlow<Boolean> = _renderSurfaceAvailable.asStateFlow()

    /** 视频轨是否选中；关闭时只保留音频，Surface 与视频输出都保持原样。 */
    private var videoTrackEnabled = true

    /** 现在是否真的会出画面：Surface 挂着且视频轨没有关闭。 */
    private val rendersPicture: Boolean get() = _renderSurfaceAvailable.value && videoTrackEnabled

    /** 播放失败事件，供界面提示“播放失败”。 */
    private val _playbackFailures = MutableSharedFlow<PlaybackFailure>(extraBufferCapacity = 1)
    val playbackFailures: SharedFlow<PlaybackFailure> = _playbackFailures.asSharedFlow()

    /** 播放失败收尾后为真：播放页返回据此退出播放页，而不是按片尾停留处理。 */
    private val _playbackFailed = MutableStateFlow(false)
    val playbackFailed: StateFlow<Boolean> = _playbackFailed.asStateFlow()

    private val _decodeMode = MutableStateFlow(DecodeMode.Hardware)
    val decodeMode: StateFlow<DecodeMode> = _decodeMode.asStateFlow()

    private val _loopMode = MutableStateFlow(LoopMode.Sequential)
    val loopMode: StateFlow<LoopMode> = _loopMode.asStateFlow()

    /** "自动播放下一个"：关时顺序播放与列表循环播完即停，单集循环不受影响。 */
    private val _autoPlayNext = MutableStateFlow(true)
    val autoPlayNext: StateFlow<Boolean> = _autoPlayNext.asStateFlow()

    /**
     * 当前画面的宽高比（宽/高）；未知时为 null。
     *
     * 引擎上报正尺寸后保持到下一次上报或本次会话结束：换集途中旧值不会先归零再回来，
     * 避免播放中来回旋转（ADR-0013）。
     */
    private val _videoAspectRatio = MutableStateFlow<Double?>(null)
    val videoAspectRatio: StateFlow<Double?> = _videoAspectRatio.asStateFlow()

    /** 起播位置设置，默认播放上次位置。 */
    private val _resumeMode = MutableStateFlow(ResumeMode.LastPosition)
    val resumeMode: StateFlow<ResumeMode> = _resumeMode.asStateFlow()

    /** 当前媒体的内嵌字幕轨道，媒体加载完成后刷新。 */
    private val _subtitleTracks = MutableStateFlow<List<SubtitleTrack>>(emptyList())
    val subtitleTracks: StateFlow<List<SubtitleTrack>> = _subtitleTracks.asStateFlow()

    /** 与当前媒体匹配的外挂字幕，按得分从高到低；已加载进轨道列表，起播不自动显示。 */
    private val _externalSubtitles = MutableStateFlow<List<MediaFile>>(emptyList())
    val externalSubtitles: StateFlow<List<MediaFile>> = _externalSubtitles.asStateFlow()

    /** 生效中的字幕；默认按起播规则定。 */
    private val _subtitleSelection = MutableStateFlow<SubtitleSelection>(SubtitleSelection.Off)
    val subtitleSelection: StateFlow<SubtitleSelection> = _subtitleSelection.asStateFlow()

    /** 定时暂停的会话状态；剩余时间不对外提供。 */
    private val _sleepTimerState = MutableStateFlow(SleepTimerState.Off)
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    /** 当前定时选项，供播放页标出勾选；未设定时或到点后为空。 */
    private val _sleepTimerOption = MutableStateFlow<SleepTimerOption?>(null)
    val sleepTimerOption: StateFlow<SleepTimerOption?> = _sleepTimerOption.asStateFlow()

    private val byNaturalName = Comparator<MediaFile> { left, right -> compareNatural(left.name, right.name) }

    /** 会话里是否有已打开的媒体。 */
    private var active = false

    /** 当前媒体的位置与时长，来自引擎回调，落库时用。 */
    private var playedPositionMillis = 0L
    private var playedDurationMillis = 0L

    /** 本次会话当前目录的原始条目，供外挂字幕匹配。 */
    private var directoryEntries: List<MediaFile> = emptyList()

    /** 上一次落库时的位置；间隔不足 [SAVE_INTERVAL_MILLIS] 的更新不写库。 */
    private var savedPositionMillis = 0L

    /** 已查到、待应用的续播位置；媒体加载完成后跳一次。 */
    private var resumePositionMillis: Long? = null

    /** 用户在本代加载内自己跳转过：尚未下发的续播位置作废，不再把画面拉回续播点。 */
    private var userSeeked = false

    /** 当前媒体是否已播到结尾；看过一遍就不再落记录。 */
    private var watchedToEnd = false

    /** 到点暂停的等待任务；没有倒计时时为 null。 */
    private var sleepTimerJob: Job? = null

    /** 播放已停在当前文件的末尾：再按播放时从头重播当前文件。 */
    private var pausedAtEpisodeEnd = false

    /** 切集目标已提前 resume，等位置前进；收尾时不再重复下发 resume。 */
    private var switchPlaybackStarted = false

    /** 当前媒体是否已打开完成。 */
    private val mediaLoaded: Boolean
        get() = generation?.mediaLoaded ?: false

    /** 当前加载目标是否有视频轨；纯音频没有可显示的画面。 */
    private val generationTargetHasVideo: Boolean
        get() = generation?.hasVideo ?: true

    /** 本次加载所处的阶段；[LoadPhase.None] 表示没有进行中的加载。 */
    private val loadPhase: LoadPhase
        get() = generation?.phase ?: LoadPhase.None

    /** 正在加载的目标下标；起播与切集共用。 */
    private val loadTargetIndex: Int
        get() = generation?.targetIndex ?: NO_MEDIA

    /** 正在加载的目标位置；ready 回调据此丢弃取消/恢复后迟到的目标事件。 */
    private val loadTargetUrl: String?
        get() = generation?.targetUrl

    /** 当前这次引擎加载的令牌；每次下发加载都由代际自己的迁移记下。 */
    private val expectedLoadToken: Int
        get() = generation?.loadToken ?: NO_LOAD_TOKEN

    /** 切集前原视频的下标与位置，失败或取消时回到这里。 */
    private var switchOriginIndex = NO_MEDIA
    private var switchOriginPositionMillis = 0L
    private var switchOriginDurationMillis = 0L

    /** 切集前原片的字幕状态；失败回滚时恢复界面，不向引擎重发命令。 */
    private var switchOriginSubtitleTracks: List<SubtitleTrack> = emptyList()
    private var switchOriginExternalSubtitles: List<MediaFile> = emptyList()
    private var switchOriginSubtitleSelection: SubtitleSelection = SubtitleSelection.Off

    /** 本次切集是否由自然播完触发；片尾恢复以它为权威判据。 */
    private var switchOriginEnded = false

    /** 原视频停在片尾：恢复时没有可等待的首帧，以文件加载完成作为就绪。 */
    private var restoreAtEndOfEpisode = false

    /** 本次切集已经报过“播放失败”；恢复再失败时不重复提示。 */
    private var switchFailureReported = false

    /** 用户在片尾恢复期间按了播放：恢复完成后从头重开，不在片尾 resume。 */
    private var restartFromStartAfterRestore = false

    /** 缓冲指示的延迟任务；加载结束时取消。 */
    private var bufferingJob: Job? = null

    /** 切集状态已就绪但新视频帧仍未上屏；用于无帧超时回退原片。 */
    private var switchFramePending = false

    /** 等新帧的累计运行时长：只在切集结束、状态已就绪却还没上屏时读它。 */
    private val pendingFrameElapsed = RunningDuration(nowMillis)

    /** 等新帧的计时任务；只在切集结束后排。 */
    private var pendingFrameJob: Job? = null

    /** 没有加载代际时的占位计时：读 0，避免空代际时到处判空。 */
    private val idleElapsed = RunningDuration(nowMillis)

    /**
     * 当前代际的累计运行时长：首次打开、打开交接、切集与恢复原片共用，
     * 退后台与 Surface 分离都不挂起，暂停也不挂起；判据与日志耗时都读它。
     */
    private val guardElapsed: RunningDuration
        get() = generation?.elapsed ?: idleElapsed

    /** 加载看护计时：到 10 秒仍无进展就判失败；重发由读失败驱动，不按时间触发。 */
    private var guardJob: Job? = null

    /** 本轮是否已重发过；每个目标最多重发一次，目标前移后重新起算。 */
    private val guardRetried: Boolean
        get() = generation?.guardRetried ?: false

    /** 重发正在准备（丢弃字节源到真正重发之间）：重复的失败回调一律忽略。 */
    private val retryInFlight: Boolean
        get() = generation?.retryInFlight ?: false

    /** 重发发生时的累计运行时长；只用于日志的事件时间线。 */
    private val loadRetriedAtMillis: Long?
        get() = generation?.retriedAtMillis

    /** 本次加载的目标前移记录；连点只并进事件时间线，不单独写日志。 */
    private val loadRetargets: List<String>
        get() = generation?.retargets ?: emptyList()

    /** 本次加载触发过的字节源重建次数，以及重试时没能执行的标记。 */
    private val loadByteSourceRebuilds: Int
        get() = generation?.byteSourceRebuilds ?: 0

    /** 本代际连续换传输次数与新传输结果：真实进展清零，同一目标连续最多两次。 */
    private val transportSwitches: Int
        get() = generation?.transportSwitches ?: 0

    private val transportResult: String?
        get() = generation?.transportResult

    /** 换传输准备中：期间的重复失败回调不再起第二次。 */
    private var transportSwitchInFlight = false

    private val loadDiscardSkipped: Boolean
        get() = generation?.discardSkipped ?: false

    /** 已观察到的事件时刻，都按累计运行时长记；只在首次出现时记一次。 */
    private val loadCompletedAtMillis: Long?
        get() = generation?.completedAtMillis
    private val loadFirstFrameAtMillis: Long?
        get() = generation?.firstFrameAtMillis
    private val loadPositionAdvancedAtMillis: Long?
        get() = generation?.positionAdvancedAtMillis

    /** 目标首次接管视频输出的时刻；用来区分「解不出帧」与「帧出了没上屏」。 */
    private val loadOutputLiveAtMillis: Long?
        get() = generation?.outputLiveAtMillis

    /** 本次加载的来源；只用于诊断日志区分打开、手动、列表与片尾。 */
    private var loadSource = LoadTrigger.Open

    /** 是否在前台；与 Surface 一起决定等新帧窗口是否挂起。 */
    private var foreground = true

    /** 控制器自身 resume 的回声令牌；只吞掉同一令牌的 PLAYBACK_RESTART，不吞真实加载事件。 */
    private val resumeActivityGate = ResumeActivityGate()

    /** 本次 Surface 重挂后是否还在等播放核心的首个新帧；等待期间铺黑底。 */
    private var awaitingSurfaceFrame = false

    /** 挂载后等首个新帧的计时；3 秒仍无帧只翻转一次视频输出。 */
    private var surfaceRestoreJob: Job? = null

    /** 本轮加载的目标位置（续播 seek 或恢复起点）；就绪时用它初始化进度，避免界面停在 0:00。 */
    private val loadStartPositionMillis: Long
        get() = generation?.startPositionMillis ?: 0L

    /** 加载期间引擎上报过的目标时长；就绪时用它初始化进度，避免拖动条被钳到最右。 */
    private val loadDurationMillis: Long
        get() = generation?.durationMillis ?: 0L

    /** 加载中发出过续播 seek；ready 要等 seek 之后的画面，不能沿用 seek 前信号。 */
    private val seekPendingForReady: Boolean
        get() = generation?.seekPendingForReady ?: false

    /** 续播 seek 在本代加载内的序号；ready 带回的序号不小于它才算这一跳之后的信号。 */
    private val requiredSeekSerial: Int
        get() = generation?.requiredSeekSerial ?: 0

    /** 续播位置是否已查明（或本次从开始位置播放，无需查询）；未查明前不能判定就绪。 */
    private val resumeLookupDone: Boolean
        get() = generation?.resumeLookupDone ?: true

    /**
     * 查询续播位置期间收到的首帧信号。查到位置就作废（等 seek 后的新信号）；
     * 没查到位置则补用它，避免首帧先到、查询又没有记录时白等到看护到点。
     */
    private val deferredReadyNeedsFrame: Boolean?
        get() = generation?.deferredReadyNeedsFrame

    /** 每次开始加载、恢复或清空都递增；迟到的续播查询不能作用到新一轮加载。 */
    private var loadGeneration = 0

    init {
        engine.setListener(if (marshalCallbacks) MarshallingListener(this, scope) else this)
    }

    /**
     * 以 [files] 为播放列表起播 [current]；列表只收媒体文件，按名称自然排序。
     * [directoryEntries] 是当前目录的原始条目（含被媒体列表过滤掉的外挂字幕），用于外挂字幕匹配。
     * [generation] 是入口分配的代际号，随失败事件回报给界面做归属判定。
     * [current] 不在列表里时不动作并返回 false。
     */
    fun openPlaylist(
        files: List<MediaFile>,
        current: MediaFile,
        generation: Int,
        directoryEntries: List<MediaFile> = emptyList(),
    ): Boolean {
        val playlist = files.filterNot { it.isDirectory }.sortedWith(byNaturalName)
        val index = playlist.indexOfFirst { it.location == current.location }
        if (index < 0) {
            // 打开不会发生：撤回交接，旧目标照常出声与出画面。
            cancelOpenHandover()
            return false
        }
        entryGeneration = generation
        // 正在播放时换列表按「打开另一个目标」处理：旧片立停出声、旧画面撤掉，
        // 不在新旧目标之间做切集回退。解码模式属于本次会话的临时选择，结束旧会话会重置成默认值。
        // 换片不向播放核心发停止：mpv 的 stop 紧跟 loadfile 会把新加载一并终止，
        // 旧片直接由新加载的 loadfile replace 替换。
        if (active) {
            beginOpenHandover()
            val decodeMode = _decodeMode.value
            replaceSession()
            _playlist.value = playlist
            this.directoryEntries = directoryEntries
            setDecodeMode(decodeMode)
            startSession(index, playlist[index])
            return true
        }
        _playlist.value = playlist
        this.directoryEntries = directoryEntries
        playAt(index)
        return true
    }

    /**
     * 打开另一个目标：旧片立即停止出声，屏上旧画面撤掉、铺黑等新帧，黑屏期间不显示缓冲提示。
     * 从浏览界面进入播放页时调用；没有会话时什么都不做。
     * 旧会话仍在首次加载、切集或恢复原片时同样按打开处理：旧加载的迟到回调一律丢弃。
     * 方向按新目标判定：屏上帧与比例在交接一开始就不再属于旧目标。
     */
    fun beginOpenHandover() {
        if (!active) return
        val current = generation ?: return
        if (current.isHandoverPending) return
        // 旧目标已就绪才留可恢复的画面事实；旧目标还在加载时没有可恢复的屏上帧。
        val snapshot = if (current.phase == LoadPhase.None) {
            HandoverSnapshot(
                kind = current.kind,
                screenFrame = current.screenFrame,
                originAspectRatio = current.originAspectRatio,
                holdBlack = current.holdBlack,
                quietBlack = current.quietBlack,
                audioOwner = current.audioOwner,
                loadToken = current.loadToken,
                mediaLoaded = current.mediaLoaded,
                hasVideo = current.hasVideo,
            )
        } else {
            null
        }
        saveSessionPosition()
        // 交接在同一代际上推进：旧加载令牌作废，迟到的就绪、出帧与失败都不再是当前代际。
        current.startHandover(snapshot)
        cancelLoadGuard()
        endPendingFrameWatchdog()
        endBufferingIndicator()
        cancelSurfaceRestore()
        _switching.value = false
        _restoring.value = false
        switchFramePending = false
        switchPlaybackStarted = false
        syncAudioMute()
        // 旧目标的比例不再属于屏上画面：新目标上报比例之前，矩形按未知处理；取消交接时原样恢复。
        aspectRatioBeforeHandover = _videoAspectRatio.value
        _videoAspectRatio.value = null
        settlePresentation()
    }

    /**
     * 打开没有真正开始（准备失败或离开播放页）：撤回交接，旧目标恢复出声与画面。
     * 旧目标在交接时还在加载、没有可恢复的画面事实时结束会话，不留永远加载中的会话。
     */
    fun cancelOpenHandover() {
        val current = generation ?: return
        if (!current.isHandoverPending) return
        val snapshot = current.handover
        if (snapshot == null) {
            diagnostics.log { "打开取消: 旧目标没有可恢复的画面事实，结束会话" }
            stop()
            return
        }
        current.restoreHandover(snapshot)
        syncAudioMute()
        // 交接期间没有新目标的比例：回到交接前的画面，比例也回到交接前那一个。
        _videoAspectRatio.value = aspectRatioBeforeHandover
        settlePresentation()
        // 屏上确实没有帧时（交接前就没有画面）按播放态回前台的路径等新帧。
        if (screenFrame == ScreenFrame.None && foreground && rendersPicture) {
            beginSurfaceRestore(reason = "打开取消")
        }
    }

    /** 换一个目标：落库旧进度并结束旧会话状态；加载代际与保留集合由 [startSession] 接着推进。 */
    private fun replaceSession() {
        _playbackFailed.value = false
        active = false
        paused = false
        endSeekPreview(commit = false)
        updateState(PlaybackState.Idle)
        _decodeMode.value = DecodeMode.Hardware
        _loopMode.value = LoopMode.Sequential
        _videoAspectRatio.value = null
        _subtitleTracks.value = emptyList()
        _externalSubtitles.value = emptyList()
        _subtitleSelection.value = SubtitleSelection.Off
        directoryEntries = emptyList()
        pausedAtEpisodeEnd = false
        watchedToEnd = false
        cancelSleepTimer()
        resetLoadSession()
    }

    /** 新建一个代际。 */
    private fun newGeneration(): LoadGeneration = LoadGeneration(nowMillis)

    /** 静音的唯一写入口：由当前代际的出声归属与预览静音推导，变化时才下发一次命令。 */
    private fun syncAudioMute() {
        val muted = mutedByOpening(generation, previewMuted)
        if (audioMuted == muted) return
        audioMuted = muted
        engine.setAudioMuted(muted)
    }

    /**
     * 打开交接的目标出画面或加载完成：解除交接静音，并重新下发一次淡入。
     * 淡入不能沿用加载开始时那一次：它在静音期间已经走完，直接放开是硬切。
     */
    private fun releaseOpeningAudio() {
        val current = generation ?: return
        if (!current.releaseAudioOwnership()) return
        syncAudioMute()
        if (!audioMuted) engine.fadeInAudio(FADE_IN_MILLIS)
    }

    /**
     * 声明此刻仍需保留的媒体位置：不在集合里的已就绪源由界面侧当场摘走、在后台关闭。
     * 只在明确知道「不再读取」的地方调用；引擎回声不更新集合，避免摘掉后一次加载的源。
     */
    private fun retainSources() {
        sourceRetain(retainedLocations())
    }

    /**
     * 普通显式播放意图的收尾：状态迁移与保留集合发布在同一处完成。
     * 打开新目标、切集与恢复原片不走这里：各自在新加载下发后发布；切集接管成功与片尾恢复收尾各再发布一次。
     */
    private fun settleExplicitIntent(state: PlaybackState) {
        updateState(state)
        retainSources()
    }

    /**
     * 此刻仍需保留的媒体位置。会话活着时，加载中的目标一定在被读取（首次、切集、恢复）；
     * 空闲时停在片尾的目标不算被读取。切集中原目标在目标接管之前仍被读取，与目标一起保留。
     * 只有网络目标持有字节源；同一位置的不同列表项算同一条源。
     */
    private fun retainedLocations(): Set<String> {
        if (!active) return emptySet()
        val media = linkedSetOf<MediaFile>()
        if (loadPhase == LoadPhase.Switching) _playlist.value.getOrNull(switchOriginIndex)?.let(media::add)
        val current = currentMedia()
        if (current != null && (loadPhase != LoadPhase.None || !stoppedAtEndOfEpisode())) media.add(current)
        return media.filter { it.source == MediaSource.Network }.mapTo(linkedSetOf()) { it.location }
    }

    /** 旧会话的进度落库；换片开始前用，避免打开交接把旧进度丢掉。 */
    private fun saveSessionPosition() {
        if (!active) return
        val indexToSave = if (loadPhase == LoadPhase.None) _currentIndex.value else switchOriginIndex
        _playlist.value.getOrNull(indexToSave)?.let { savePosition(media = it, force = true) }
    }

    /** 切换到播放列表索引 [index] 的条目；超出范围、首次加载、切集或恢复期间不动作。 */
    fun playAt(index: Int) {
        // 加载期间播放列表条目不可用：切集时目标只能按上一集/下一集前移，首次加载时不动作。
        if (loadPhase != LoadPhase.None) {
            diagnostics.log { "播放列表选择未执行: ${loadPhaseLabel(loadPhase)}阶段（索引 $index）" }
            return
        }
        playIndex(index, source = LoadTrigger.Playlist)
    }

    private fun playIndex(index: Int, originAtEnd: Boolean = false, source: LoadTrigger = LoadTrigger.Manual) {
        val media = _playlist.value.getOrNull(index)
        if (media == null) {
            diagnostics.log { "播放目标不存在: 索引 $index" }
            return
        }
        if (active) {
            startSwitch(index, media, originAtEnd, source)
        } else {
            startSession(index, media)
        }
    }

    /** 按媒体位置切换，不把列表视图的下标当作播放下标。 */
    fun play(media: MediaFile) {
        val index = _playlist.value.indexOfFirst { it.location == media.location }
        if (index < 0) {
            diagnostics.log { "播放列表不含该条目: ${media.name}" }
            return
        }
        playAt(index)
    }

    /** 名称自然排序下的下一集；列表末尾时不动作。切集缓冲期间实时前移目标。 */
    fun next() {
        playAdjacent(_currentIndex.value + 1)
    }

    /** 名称自然排序下的上一集；列表开头时不动作。切集缓冲期间实时前移目标。 */
    fun previous() {
        playAdjacent(_currentIndex.value - 1)
    }

    private fun playAdjacent(index: Int) {
        when (loadPhase) {
            // 目标回到原集时直接取消切集，回原位置恢复，不再重新加载同一集。
            LoadPhase.Switching -> if (index == switchOriginIndex) cancelSwitch() else retargetSwitch(index)
            // 首次加载与恢复阶段再次选择相邻集：从当前目标开始切集，原来那次加载作废。
            else -> playIndex(index)
        }
    }

    /**
     * 取消进行中的切集并回到原视频：恢复原位置并保持暂停。
     * 返回是否确实取消了切集；没有切集时返回 false。
     */
    fun cancelSwitch(): Boolean {
        if (loadPhase != LoadPhase.Switching) return false
        diagnostics.log { "切集取消: ${_playlist.value.getOrNull(switchOriginIndex)?.name ?: ""}" }
        restoreOrigin()
        return true
    }

    /**
     * 绑定界面后注入字节源出口：丢弃（退后台、切集重发前）与保留集合（此刻仍需保留的媒体位置）。
     * 字节源由界面侧持有，服务只负责构造控制层；丢弃返回是否真的丢了源，只有真丢才计入字节源重建次数。
     */
    fun attachNetworkSources(
        discardByteSources: suspend () -> Boolean,
        retain: (Set<String>) -> Unit,
    ) {
        loadSourceDiscard = discardByteSources
        sourceRetain = retain
    }

    /**
     * 界面前后台上报：加载看护不因前后台变化挂起，切集计时照常累计。
     * 后台播放开着时 Surface 可能还在，前后台与 Surface 分开记、同一处结算。
     * 回前台时播放态一律撤掉屏上旧画面，纯黑等新帧；暂停态保留最后一帧。
     * 退后台取消这次等新帧恢复：后台看不见画面，也不触发 3 秒无帧翻转。
     */
    fun setAppInForeground(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        if (foreground) {
            // 播放态撤旧画面等新帧；暂停态保留最后一帧，没有帧时补一次位置中性刷新。
            if (paused) restorePausedFrameIfNoPicture() else dropFrameOnForegroundReturn()
        } else {
            // 后台不做 3 秒无帧翻转：只收计时，恢复本身与已发出的刷新留着，
            // 回前台重进同一次恢复，不重复刷新。
            cancelSurfaceRestoreTimer()
        }
        updateLoadTimers()
    }

    /**
     * 回前台播放态不保留旧画面：撤掉屏上那一帧，纯黑等下一个新帧。
     * 暂停态保留最后一帧，由 Surface 重挂的位置中性刷新重解，两条路径互不重叠。
     * 片尾黑底与本来就没有画面时不处理。
     */
    private fun dropFrameOnForegroundReturn() {
        if (!active || paused || holdBlack) return
        if (screenFrame != ScreenFrame.None) {
            // 撤帧已经发生：即使处于加载/切集阶段、本次不进入等新帧等待，黑屏期间也不显示提示。
            generation?.dropFrameQuietly()
            settlePresentation()
        }
        // 与 Surface 重挂同一条等新帧路径：3 秒无新帧翻转一次视频输出，等待有上限。
        val waiting = beginSurfaceRestore(reason = "回前台播放态")
        // 本来就没有画面但确实进入等待：同样按黑屏无提示处理。
        if (waiting && !_picturePlacement.value.showsPicture) {
            generation?.dropFrameQuietly()
            settlePresentation()
        }
    }

    /**
     * 暂停态回前台应当保留最后一帧；屏上已经没有帧（例如后台切集失败后回退原片）时，
     * 走与 Surface 重挂同一条位置中性刷新，等播放核心重解当前帧。后台不做，避免多余命令。
     */
    private fun restorePausedFrameIfNoPicture() {
        if (!active || !paused || !foreground || holdBlack) return
        if (screenFrame != ScreenFrame.None) return
        if (!rendersPicture) return
        beginSurfaceRestore(reason = "回前台暂停态")
    }

    /**
     * 界面在 Surface 挂上或分离时上报；没有画面时加载不再等出帧。
     * Surface 重新可用时补一次就绪检查，确保后台完成的加载不会被重新拉回等待。
     */
    fun setRenderSurfaceAvailable(available: Boolean) {
        val wasAvailable = _renderSurfaceAvailable.value
        _renderSurfaceAvailable.value = available
        if (available) {
            if (!wasAvailable && rendersPicture) beginSurfaceRestore()
        } else {
            if (wasAvailable) diagnostics.log("Surface 分离")
            // Surface 销毁后屏幕上没有画面：回前台按黑底等首个新帧。
            // 打开交接要恢复的画面事实随 Surface 一起消失，撤销时不能再声称还有帧。
            if (generation?.isHandoverPending == true) generation?.clearHandover()
            generation?.dropFrame()
            settlePresentation()
            cancelSurfaceRestore()
        }
        updateLoadTimers()
        finishLoadWithoutSurface()
        evaluateDeferredReady()
    }

    /**
     * 画面载体产出「画面已就位」：纹理里有帧，[laidOutWidth]/[laidOutHeight] 是视图此刻的布局宽高。
     * 屏上还没有画面时，撤黑只认这一条，且只认归属本次加载的帧。
     *
     * 本次加载确认会出画面之前到达的帧可能是上一条视频残留的缓冲，当场不撤黑；切集期间先记下，
     * 暂停态没有后续帧，确认到达时重新判一次。
     *
     * 矩形是否已按当前比例提交由这里用自己的摆放结论判：视图还是旧矩形时就撤黑，会露出一帧
     * 按新几何渲染、按旧几何显示的画面。比例未知的那一帧没有可显示的几何，不算有画面，
     * 等比例到达再采纳。
     *
     * 这里的比例闸只决定「这一帧能不能采纳」；[PicturePlacement.blackLayer] 里的比例判据决定
     * 「这一刻盖不盖」，两者取同一个 [hasKnownVideoAspectRatio]，不是两套判据。
     */
    fun onPicturePresented(laidOutWidth: Int, laidOutHeight: Int) {
        // 布局事实先记下：比例晚到时要拿它判那一刻的矩形是否已提交。
        carrierLaidOutSize = VideoDisplaySize(laidOutWidth, laidOutHeight)
        if (!active || !mediaLoaded) return
        if (screenFrame != ScreenFrame.None && screenFrame != ScreenFrame.Origin) return
        // 帧归属：本次加载确认会出画面之前到达的帧可能是上一条视频残留的缓冲，不算本次加载的帧。
        if (!switchOutputLive) {
            carrierFrameAwaitingOutput = loadPhase == LoadPhase.Switching
            return
        }
        judgeCarrierFrame()
    }

    /** 载体这一帧能不能采纳：比例已知、视图矩形已提交、窗口几何已生效，三条都成立才撤黑。 */
    private fun judgeCarrierFrame() {
        if (!hasKnownVideoAspectRatio(_videoAspectRatio.value)) {
            // 帧已经到了、比例还没到：记下载体已经确认，比例到达即采纳，不等下一帧。
            carrierFrameAwaitingAspect = true
            return
        }
        // 视图矩形还没提交时不算已就位：布局跟上后载体再回报一次，那时才放行。
        if (!carrierRectCommitted()) return
        // 窗口几何还没生效时放行会露出旧几何那一帧：宁可黑底等，也不显示被拉伸的画面。
        if (!engine.isViewportApplied()) return
        adoptTargetFrame()
    }

    /**
     * 本次加载确认会出画面：暂停态切集没有后续帧，确认之前到达的那一帧现在按本次加载的帧重新判一次。
     */
    private fun settleCarrierFrameAwaitingOutput() {
        if (!carrierFrameAwaitingOutput) return
        carrierFrameAwaitingOutput = false
        if (!paused || !mediaLoaded) return
        if (screenFrame != ScreenFrame.None && screenFrame != ScreenFrame.Origin) return
        judgeCarrierFrame()
    }

    /** 视图矩形是否已按摆放结论提交：布局宽高取画面载体最近一次回报，没回报过不算提交。 */
    private fun carrierRectCommitted(): Boolean {
        val laidOut = carrierLaidOutSize ?: return false
        return pictureViewportCommitted(_picturePlacement.value.viewport, laidOut.width, laidOut.height)
    }

    /**
     * 界面喂入画面摆放的输入事实：视频区容器尺寸（像素）与是否还在等屏幕方向。
     *
     * 容器尺寸变化当场提交几何，视图矩形换成新容器的内接矩形；界面每次重组都上报当前事实，
     * 事实没变不重排提交。播放核心视口固定为视频显示尺寸，容器几何变化不让播放核心重解，
     * 因此不等帧，也不要一次重绘；缩放由画面载体采样完成。
     */
    fun onPicturePlacementFacts(containerWidth: Int, containerHeight: Int, orientationPending: Boolean) {
        val current = _picturePlacement.value
        val geometry =
            if (containerWidth > 0 && containerHeight > 0) {
                current.withGeometry(
                    containerWidth = containerWidth.toFloat(),
                    containerHeight = containerHeight.toFloat(),
                )
            } else {
                current
            }
        val next = geometry.withOrientationPending(orientationPending)
        if (next != current) {
            _picturePlacement.value = next
        }
    }

    /**
     * 暂停态位置中性刷新的放行判据：有可渲染画面、没有加载占着画面、不是片尾暂停或已到结尾，
     * 也不在等切集目标帧。
     */
    private fun canRefreshPausedFrame(): Boolean =
        active &&
            rendersPicture &&
            loadPhase == LoadPhase.None &&
            !holdBlack &&
            !pausedAtEpisodeEnd &&
            !reachedEnd() &&
            !switchFramePending

    /**
     * 关闭视频轨只保留音频，或重新选回视频轨。
     *
     * 只改轨道选择：Surface 与视频输出不拆不重建，音频不暂停也不重配。
     * 关闭期间按没有可渲染画面处理：加载以文件完成作为就绪。
     */
    fun setVideoTrackEnabled(enabled: Boolean) {
        if (enabled == videoTrackEnabled) return
        videoTrackEnabled = enabled
        engine.setVideoTrackEnabled(enabled)
        updateLoadTimers()
        diagnostics.log { "视频轨: ${if (enabled) "开" else "关"}" }
    }

    /**
     * Surface 重挂、回前台播放态撤帧，或回前台暂停态没有画面时，等播放核心的首个新帧。
     * 暂停态没有新解码帧，先请求一次位置中性的精确刷新（不改变播放位置），
     * 以刷新自己的 PLAYBACK_RESTART（帧上屏回执）为撤黑判据，仅暂停态生效（ADR-0026）；
     * 播放态不 seek，只等播放位置前进。每次进入恢复都允许一次刷新；退后台只收掉翻转计时，
     * 回前台重进同一次恢复时不重复刷新。
     * 片尾与切集还在等目标帧时不刷新。等待超时只翻转一次视频输出，不 seek、不改播放位置。
     */
    private fun beginSurfaceRestore(reason: String = "Surface 重挂"): Boolean {
        // 同一次恢复里重挂与回前台可能各调一次：已有等待在跑时不重复刷新、也不重开计时。
        // 等待还在但计时已收（比如当时没有 Surface、或退后台收掉了计时）：允许重新进入，
        // 重挂后仍有 3 秒兜底，但已经发过的刷新不再补一次。
        if (awaitingSurfaceFrame && surfaceRestoreJob != null) return false
        // 同一次恢复只发一次刷新：上一次发的还在等回执，重进同一次恢复不再补。
        val refreshAllowed = !awaitingSurfaceFrame
        cancelSurfaceRestore()
        if (!active) return false
        // 加载仍在等新帧时沿用加载的等待，不覆盖加载的就绪状态。
        if (loadPhase != LoadPhase.None) return false
        // 片尾黑底不显示画面，不需要恢复。
        if (holdBlack) return false
        awaitingSurfaceFrame = true
        diagnostics.log {
            "$reason: 等待新帧 | 播放状态: ${_state.value} | 暂停: ${if (paused) "是" else "否"} | " +
                "阶段: ${loadPhaseLabel(loadPhase)}"
        }
        // 暂停态没有新解码帧：请求播放核心按当前位置重解一帧，不改变播放位置。
        // 片尾不刷新，避免 seek 重新触发 eof；切集还在等目标帧时交给原看护，不插刷新；
        // 本次恢复只发一次。
        if (paused) {
            if (refreshAllowed && canRefreshPausedFrame()) engine.refreshFrame()
        } else {
            // 播放态靠位置前进证明新帧上屏：武装引擎的下一条回报，不 seek。
            engine.awaitFramePresentation()
        }
        // 刷新回执可能同步到达并已收尾：不再启动超时翻转。
        if (!awaitingSurfaceFrame) return true
        surfaceRestoreJob = scope.launch {
            try {
                val startedAtMillis = nowMillis()
                delay(SURFACE_RESTORE_WAIT_MILLIS)
                // 退后台取消等待之外再判一次前台：翻转会重建整条视频输出，后台不能做。
                if (!active || !rendersPicture || !foreground) return@launch
                if (loadPhase != LoadPhase.None || !awaitingSurfaceFrame) return@launch
                awaitingSurfaceFrame = false
                engine.flipVideoOutput()
                diagnostics.log {
                    "Surface 恢复: ${SURFACE_RESTORE_WAIT_MILLIS / 1_000} 秒无新帧，翻转视频输出 | " +
                        "播放状态: ${_state.value} | 暂停: ${if (paused) "是" else "否"} | " +
                        "阶段: ${loadPhaseLabel(loadPhase)} | 耗时: ${nowMillis() - startedAtMillis}ms"
                }
            } finally {
                val runningJob = coroutineContext[Job]
                if (surfaceRestoreJob === runningJob) surfaceRestoreJob = null
            }
        }
        return true
    }

    /** 结束本次恢复等待：迟到的翻转不再下发，旧画面留到真正出帧。 */
    private fun cancelSurfaceRestore() {
        cancelSurfaceRestoreTimer()
        awaitingSurfaceFrame = false
    }

    /** 只收翻转计时：恢复本身没结束，等待与已发出的刷新都留着。 */
    private fun cancelSurfaceRestoreTimer() {
        surfaceRestoreJob?.cancel()
        surfaceRestoreJob = null
    }

    /**
     * 后台策略触发的暂停：保留片尾黑底。
     * 用户主动暂停仍走 [pause]。
     */
    fun pauseForBackground() {
        if (!active) return
        paused = true
        // 退后台时手势不再有收尾；落定预览并恢复声音，避免静音留到后台。
        endSeekPreview(commit = true)
        engine.pause()
        settleStartedSwitchAsPaused()
        // 后台暂停同样按意图立刻反映：通知栏与退后台判定都读这个状态。
        if (loadPhase == LoadPhase.None) settleExplicitIntent(PlaybackState.Paused)
    }

    /** 已经收到目标就绪并开始播放的切集：此时暂停按“已就绪暂停”收尾。 */
    private fun settleStartedSwitchAsPaused() {
        if (loadPhase != LoadPhase.Switching || !switchPlaybackStarted) return
        finishReady(LoadPhase.Switching)
    }

    /** 新起播一个会话：没有旧媒体要保留，画面从黑屏开始。 */
    private fun startSession(index: Int, media: MediaFile) {
        _playbackFailed.value = false
        loadSource = LoadTrigger.Open
        logLoadStart(media, index)
        // 打开交接的代际直接推进到新目标；没有交接时建立「首次打开」的新代际。
        val handover = generation?.takeIf { it.isHandoverPending }
        val current = handover ?: newGeneration()
        generation = current
        if (handover != null) {
            // 打开交接才静音：旧片已经停声，新目标出画面或加载完成前不放声。
            current.beginOpen(index, media.playbackLocation)
        } else {
            current.beginFirst(index, media.playbackLocation)
        }
        _currentIndex.value = index
        _progress.value = PlaybackProgress()
        endSeekPreview(commit = false)
        _subtitleTracks.value = emptyList()
        _externalSubtitles.value = emptyList()
        _subtitleSelection.value = SubtitleSelection.Off
        active = true
        paused = false
        playedPositionMillis = 0
        playedDurationMillis = 0
        savedPositionMillis = 0
        resumePositionMillis = null
        watchedToEnd = false
        pausedAtEpisodeEnd = false
        restoreAtEndOfEpisode = false
        switchOriginEnded = false
        switchFailureReported = false
        switchFramePending = false
        switchPlaybackStarted = false
        beginLoadTracking()
        syncAudioMute()
        settlePresentation()
        _switching.value = false
        _restoring.value = false
        restartFromStartAfterRestore = false
        updateState(PlaybackState.Loading)
        beginBufferingIndicator()
        // 首次打开与切集共用同一套看护：读失败重发一次，10 秒无进展判失败。
        beginLoadGuard(newSwitch = true)
        resetSeekForNewLoad()
        current.beginAttempt(engine.start(media.playbackLocation, paused = false))
        engine.fadeInAudio(FADE_IN_MILLIS)
        lookUpResumePosition(index, media)
        // 新加载已经下发：被换下的目标此刻才移出保留集合。
        retainSources()
    }

    /**
     * 切集：立即暂停原视频，前台沿用屏上旧画面（按原片比例摆放），后台撤掉旧画面铺黑，再加载目标；
     * 目标自己的帧上屏后才换画面或撤黑。
     * 进度保持在原视频上，直到目标就绪。
     */
    private fun startSwitch(
        index: Int,
        media: MediaFile,
        originAtEnd: Boolean = false,
        source: LoadTrigger = LoadTrigger.Manual,
    ) {
        _playbackFailed.value = false
        loadSource = source
        logLoadStart(media, index)
        val targetAddress = media.playbackLocation.takeIf { it.startsWith("http") }?.substringBeforeLast("/") ?: "本地"
        diagnostics.log { "切集开始: ${media.name} | 目标地址: $targetAddress" }
        switchOriginIndex = _currentIndex.value
        // 首次加载还没有播放位置事件：起点取这次加载的起播位置（续播位置或 0），不能落回 0。
        switchOriginPositionMillis =
            if (loadPhase == LoadPhase.Initial) loadStartPositionMillis else playedPositionMillis
        switchOriginDurationMillis = playedDurationMillis
        switchOriginEnded = originAtEnd
        switchOriginSubtitleTracks = _subtitleTracks.value
        switchOriginExternalSubtitles = _externalSubtitles.value
        switchOriginSubtitleSelection = _subtitleSelection.value
        switchFailureReported = false
        // 切集起点屏幕上的画面与比例都取自摆放结论：前台有画面时沿用为 Origin，
        // 后台切集不继承屏上旧画面。
        val placement = _picturePlacement.value
        val inheritOrigin = foreground && placement.showsPicture
        // 打开交接中被切集接管：交接的静音属于旧代际，换到切集代际前必须先停住声音。
        engine.pause()
        // 切集建立新代际：前台沿用旧画面，后台铺黑等新帧；旧代际的静音与令牌到此作废。
        val current = newGeneration()
        generation = current
        current.beginSwitch(
            targetIndex = index,
            targetUrl = media.playbackLocation,
            inheritOrigin = inheritOrigin,
            originAspectRatio = if (inheritOrigin) placement.aspectRatio else null,
        )
        syncAudioMute()
        // 切集起点没有目标比例：目标上报之前，黑底期间的矩形不沿用原片比例。
        _videoAspectRatio.value = null
        // 手动切集完成即自动播放，即使切集前处于暂停；失败恢复会重新置为暂停。
        // 只在首次切集清除，切集中再前移目标时保留用户之后的暂停意图。
        paused = false
        applySwitchTarget(index, newSwitch = true)
        beginBufferingIndicator()
        startSwitchTarget()
    }

    /**
     * 唯一的派生点：把当前事实交给 [deriveSurfacePresentation]，再收进画面摆放结论。
     * 切集起点、新帧上屏、切集就绪、失败或取消回原片、新加载开始、会话结束、Surface 重建时调用；
     * 「撤旧帧」与「比例采纳」都只在这里一起发生。
     */
    private fun settlePresentation() {
        val presentation = deriveSurfacePresentation(
            screenFrame = screenFrame,
            targetHasVideo = generationTargetHasVideo,
            holdBlack = holdBlack,
            originAspectRatio = originAspectRatio,
            targetAspectRatio = _videoAspectRatio.value,
            quietBlack = generationQuietBlack,
        )
        val wasShowingPicture = _picturePlacement.value.showsPicture
        _picturePlacement.value = _picturePlacement.value.withPresentation(presentation)
        _targetHasVideo.value = presentation.targetHasVideo
        _quietBlack.value = presentation.quietBlack
        // 画面由有变无才是真的撤帧：载体纹理里那一帧不再算数，新目标要等自己的帧才撤黑。
        // 屏上本来就没有画面时再作废没有帧可撤，还会把刚记下的待采纳确认一起清掉。
        if (wasShowingPicture && !presentation.showsPicture) {
            _frameDiscards.value += 1
            // 载体之前那次确认随作废一起失效，不能拿它去配后到的比例。
            carrierFrameAwaitingAspect = false
            carrierFrameAwaitingOutput = false
        }
    }

    /** 切集目标切换时共用的状态重置；缓冲计时由调用方决定。 */
    private fun applySwitchTarget(index: Int, newSwitch: Boolean) {
        _currentIndex.value = index
        beginLoadTracking()
        restartPendingFrameWindow()
        _switching.value = true
        _restoring.value = false
        restartFromStartAfterRestore = false
        endSeekPreview(commit = false)
        _subtitleTracks.value = emptyList()
        _externalSubtitles.value = emptyList()
        _subtitleSelection.value = SubtitleSelection.Off
        resumePositionMillis = null
        watchedToEnd = false
        pausedAtEpisodeEnd = false
        savedPositionMillis = 0
        restoreAtEndOfEpisode = false
        switchPlaybackStarted = false
        updateState(PlaybackState.Loading)
        // 计时以最近一次目标重新起算：目标前移也从头给一次读失败重发与 10 秒判失败。
        beginLoadGuard(newSwitch)
    }

    /**
     * 切集缓冲期间再次选择上一集/下一集：只把目标前移，直接加载最终目标。
     * 缓冲计时沿用第一次切集，上一轮记下的载体确认不带进新目标。
     */
    private fun retargetSwitch(index: Int) {
        val media = _playlist.value.getOrNull(index) ?: return
        // 连点只把目标前移并进事件时间线，不再单独写一行日志。
        generation?.noteRetarget(media.name, guardElapsed.elapsedMillis())
        generation?.retarget(index, media.playbackLocation)
        // 目标前移后比例按切集起点同口径清空：中间目标的比例不能摆到最终目标的画面上。
        _videoAspectRatio.value = null
        applySwitchTarget(index, newSwitch = false)
        startSwitchTarget()
    }

    /**
     * 失败或取消切集后回到原片的共同状态：进度、暂停、字幕与出帧等待。
     * 只改控制层状态，不向引擎发命令。返回 null 表示原片条目已不存在。
     */
    private fun restoreOriginBaseState(): MediaFile? {
        val originIndex = switchOriginIndex
        val origin = _playlist.value.getOrNull(originIndex)
        if (origin == null) {
            resetLoadState()
            return null
        }
        endBufferingIndicator()
        generation?.resetReadyForLoad(resumeLookupDone = true)
        beginReadyTracking()
        switchPlaybackStarted = false
        restartFromStartAfterRestore = false
        _currentIndex.value = originIndex
        generation?.noteLoadStartPosition(switchOriginPositionMillis)
        playedPositionMillis = switchOriginPositionMillis
        playedDurationMillis = switchOriginDurationMillis
        _progress.value = PlaybackProgress(switchOriginPositionMillis, switchOriginDurationMillis)
        savedPositionMillis = switchOriginPositionMillis
        resumePositionMillis = null
        watchedToEnd = false
        pausedAtEpisodeEnd = false
        // 回退一律保持暂停：当前意图是继续播放时，这个意图在这里被丢弃。
        if (!paused) {
            diagnostics.log { "切集回退保持暂停: 丢弃继续播放的意图" }
        }
        paused = true
        _restoring.value = false
        _subtitleTracks.value = switchOriginSubtitleTracks
        _externalSubtitles.value = switchOriginExternalSubtitles
        _subtitleSelection.value = switchOriginSubtitleSelection
        updateState(PlaybackState.Paused)
        return origin
    }

    /** 用当前目标向引擎下发 loadfile；切集与重定向共用。 */
    private fun startSwitchTarget() {
        val media = _playlist.value.getOrNull(loadTargetIndex) ?: return
        resetSeekForNewLoad()
        generation?.beginAttempt(engine.start(media.playbackLocation, paused = true))
        engine.fadeInAudio(FADE_IN_MILLIS)
        lookUpResumePosition(loadTargetIndex, media)
        // 新加载已经下发：前一个目标此刻才移出保留集合。
        retainSources()
    }

    fun pause() {
        if (!active) return
        clearRestoreHoldOnUserAction()
        // 暂停不挂起加载看护，也不挂起等新帧窗口。
        paused = true
        engine.pause()
        settleStartedSwitchAsPaused()
        // 暂停按用户意图立刻生效，不等引擎回声；加载阶段的状态由就绪流程按意图定。
        if (loadPhase == LoadPhase.None) settleExplicitIntent(PlaybackState.Paused)
    }

    /**
     * 继续播放；播放位置停在文件末尾时从头重播当前文件，否则接在暂停处继续。
     */
    fun resume() {
        // 播完或失败后按播放：重开当前文件，和屏上播放键一致。
        if (_state.value == PlaybackState.Ended) {
            if (_currentIndex.value != NO_MEDIA) playAt(_currentIndex.value)
            return
        }
        if (!active) return
        clearRestoreHoldOnUserAction()
        paused = false
        // 打开交接还没有新目标：只记播放意图，等新目标加载时按它起播。
        if (loadPhase == LoadPhase.Pending) return
        // 切集加载中的继续只记为意图；已经就绪并开始播放时补发一次 resume。
        if (loadPhase == LoadPhase.Switching) {
            if (switchPlaybackStarted) resumeEngineForSwitch()
            return
        }
        if (loadPhase == LoadPhase.Restoring) {
            // 片尾恢复没有可续播位置：文件重新打开后从头开始，不在片尾立即再次 EOF。
            if (restoreAtEndOfEpisode) restartFromStartAfterRestore = true
            return
        }
        if (stoppedAtEndOfEpisode()) {
            // 从头重开当前文件，避免在片尾 resume 后立刻再次结束。
            playAt(_currentIndex.value)
            return
        }
        if (switchFramePending) {
            resumeEngineForSwitch()
        } else {
            engine.resume()
        }
        // 继续播放按用户意图立刻生效，不等引擎回声；加载阶段由就绪流程按意图定。
        if (loadPhase == LoadPhase.None) settleExplicitIntent(PlaybackState.Playing)
    }

    /** 音频输出中断（耳机拔出、蓝牙断连）：立即暂停，不自动恢复，等用户手动继续。 */
    fun handleAudioOutputLost() {
        if (!active) return
        paused = true
        engine.pause()
        settleStartedSwitchAsPaused()
        settleExplicitIntent(PlaybackState.Paused)
    }

    /**
     * 播放/暂停：按播放意图取反，一次按下就改写意图；任何加载阶段都可执行，
     * 加载中的意图由首次就绪、切集就绪或恢复就绪按它收尾。
     */
    fun togglePlayPause() {
        // 传输恢复耗尽后停在错误态：播放键按当前目标与位置重新加载，不是只恢复一个读不动的引擎。
        if (_playbackFailed.value && _state.value == PlaybackState.Paused && _currentIndex.value != NO_MEDIA) {
            playAt(_currentIndex.value)
            return
        }
        if (paused) resume() else pause()
    }

    fun stop() {
        discardSession()
        engine.stop()
    }

    /**
     * 丢弃当前会话并回到空闲：保存进度、清状态。
     * 是否向播放核心发停止由调用方决定：换列表替换当前播放时不发 stop，
     * 旧片由新加载的 loadfile replace 直接替换。
     */
    private fun discardSession() {
        _playbackFailed.value = false
        // 切集与恢复阶段记的是起点；首次加载没有起点，取正在加载的当前目标。
        val indexToSave = when (loadPhase) {
            LoadPhase.Switching, LoadPhase.Restoring -> switchOriginIndex
            else -> _currentIndex.value
        }
        // 片尾恢复的原片已经看完，退出时不再写回片尾附近的进度。
        val skipEndRestoreSave = loadPhase == LoadPhase.Restoring && restoreAtEndOfEpisode
        if (active) {
            if (!skipEndRestoreSave) {
                _playlist.value.getOrNull(indexToSave)?.let { savePosition(media = it, force = true) }
            }
        }
        active = false
        paused = false
        endSeekPreview(commit = false)
        // 真正停止：没有目标还在被读取，保留集合清空。
        settleExplicitIntent(PlaybackState.Idle)
        _decodeMode.value = DecodeMode.Hardware
        _loopMode.value = LoopMode.Sequential
        _videoAspectRatio.value = null
        _subtitleTracks.value = emptyList()
        _externalSubtitles.value = emptyList()
        _subtitleSelection.value = SubtitleSelection.Off
        directoryEntries = emptyList()
        pausedAtEpisodeEnd = false
        resetLoadState()
        cancelSleepTimer()
    }

    /** 设定定时暂停：替换已有的定时，不叠加。 */
    fun startSleepTimer(option: SleepTimerOption) {
        cancelSleepTimer()
        _sleepTimerOption.value = option
        when (option) {
            SleepTimerOption.EndOfEpisode -> _sleepTimerState.value = SleepTimerState.EndOfEpisode
            is SleepTimerOption.AfterDuration -> {
                _sleepTimerState.value = SleepTimerState.Countdown
                sleepTimerJob = scope.launch {
                    delay(option.minutes * MINUTE_MILLIS)
                    pauseOnSleepTimerElapsed()
                }
            }
        }
    }

    /** 取消定时暂停；没设定时或已经到点时也回到关。 */
    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimerState.value = SleepTimerState.Off
        _sleepTimerOption.value = null
    }

    /**
     * 拖动中的预览：预览位置取手指当前的真实位置，[requestSeek] 只决定这一刻要不要下发 seek。
     * 首次加载、切集、恢复原片与时长未知时什么都不写，行为与现状一致。
     */
    fun updateSeekPreview(positionMillis: Long, requestSeek: Boolean) {
        if (!previewTo(positionMillis, requestSeek)) return
        // 拖动期间靠 [seekPreviewHeartbeat] 续命：按住不动不是手感事件，不能当作预览结束。
        if (previewEndJob == null) schedulePreviewEnd(PREVIEW_IDLE_TIMEOUT_MILLIS, commit = false)
    }

    /** 拖动期间的心跳：只要还在拖，兜底就不收尾。 */
    fun seekPreviewHeartbeat() {
        if (_seekPreviewMillis.value == null) return
        schedulePreviewEnd(PREVIEW_IDLE_TIMEOUT_MILLIS, commit = false)
    }

    /**
     * 滚轮调时长的一档：以最后一次已下发的 seek 目标为基数累计 [deltaMillis]，返回新的预览目标。
     * 基数不看播放位置有没有跟上，播放核心还在上一跳时就接着那个落点继续走，连滚按格累加。
     * 一格就是一次完整的跳转：下发后当场收尾并解除静音，不设等待窗口。
     */
    fun updateSeekPreviewBy(deltaMillis: Long): Long? {
        if (!active) return null
        val durationMillis = playedDurationMillis
        if (durationMillis <= 0L) return null
        val baseMillis = lastIssuedSeekTargetMillis ?: playedPositionMillis
        val target = (baseMillis + deltaMillis).coerceIn(0L, durationMillis)
        if (target == baseMillis) return null
        if (!previewTo(target, requestSeek = true)) return null
        endSeekPreview(commit = true)
        return target
    }

    /** 松手或取消拖动：落点取最后一次已下发的目标，声音当场恢复；没有预览时不动作。 */
    fun commitSeekPreview() {
        endSeekPreview(commit = true)
    }

    /**
     * 立即跳转到 [positionMillis]：与松手收尾同一条路径，声音当场恢复，seek 不做淡入。
     * 目标文件还没打开时（首次加载与恢复原片的加载期）不下发，避免 seek 打到旧文件上；
     * 切集期照常下发，预览与松手收尾仍各受自己的加载期闸门约束。
     */
    fun seekTo(positionMillis: Long) {
        if (!active) return
        if (!mediaLoaded && loadPhase != LoadPhase.Switching) return
        // 用户自己跳转后，尚未下发的续播位置作废，不再把画面拉回续播点。
        userSeeked = true
        resumePositionMillis = null
        endSeekPreview(commit = true, commitTarget = positionMillis, external = true)
    }

    /** 预览的唯一写入入口：不允许预览时连标志都不写。返回是否进入了预览。 */
    private fun previewTo(positionMillis: Long, requestSeek: Boolean): Boolean {
        if (!active || !previewSeekAllowed()) return false
        // 新的拖动接管进度显示：上一次落定的等待作废，旧目标不再回写界面。
        clearLandingSeek()
        val target = positionMillis.coerceAtLeast(0)
        // 预览目标恒为手指真实位置：死区只拦下发，不参与目标本身。
        _seekPreviewMillis.value = target
        if (requestSeek) issuePreviewSeek(target)
        return true
    }

    /** 下发一次预览 seek；是否重发由界面按像素死区判定，仍在执行的那一跳被改写后重新下发，队列只留最后目标。 */
    private fun issuePreviewSeek(target: Long) {
        val clamped = previewSeekTarget(target)
        acquirePreviewMute()
        lastPreviewSeekTargetMillis = clamped
        lastPreviewSeekId = engine.previewSeekTo(clamped).seekId
    }

    /**
     * 预览下发与落定的目标都离片尾留出安全余量：落进这条带里的 seek 会把文件推到片尾，
     * 触发 eof-reached 的播完判定。余量严格大于「播完」容差，夹取结果才在播完带外。
     * 时长本身不超过余量时，余量按半程缩，保证预览仍有可拖动的区间；
     * 这种短片里任何位置都可能落在播完带内，由预览守卫兜底。
     */
    private fun previewSeekTarget(positionMillis: Long): Long {
        val durationMillis = playedDurationMillis
        if (durationMillis <= 0L) return positionMillis
        val margin = minOf(PREVIEW_END_MARGIN_MILLIS, durationMillis / 2)
        val limit = (durationMillis - margin).coerceAtLeast(0L)
        return positionMillis.coerceIn(0L, limit)
    }

    /** 兜底：预览活跃但 [settleMillis] 内没有心跳时自动收尾。 */
    private fun schedulePreviewEnd(settleMillis: Long, commit: Boolean) {
        previewEndJob?.cancel()
        previewEndJob = scope.launch {
            delay(settleMillis)
            // 兜底收尾只清状态与声音，不落定、不改写与预览无关的播放状态。
            endSeekPreview(commit = commit)
        }
    }

    /**
     * 预览的唯一结束入口：收起预览位置与兜底计时，并当场恢复声音。
     * [commit] 为真时落定画面：落点取最后一次已下发的目标，一律不补发；
     * [commitTarget] 为外部跳转的目标，照常下发一次普通 seek。
     * [external] 为真表示外部跳转：不受加载期闸门约束。
     */
    private fun endSeekPreview(commit: Boolean, commitTarget: Long? = null, external: Boolean = false) {
        previewEndJob?.cancel()
        previewEndJob = null
        // 最后一次已下发的预览目标与它的身份：松手的落点就是它，不再补发。
        val issued = lastPreviewSeekTargetMillis?.let { target ->
            lastPreviewSeekId?.let { seekId -> target to seekId }
        }
        _seekPreviewMillis.value = null
        lastPreviewSeekTargetMillis = null
        lastPreviewSeekId = null
        // 静音只属于拖动期间：松手即解除，不等落定回执。
        releasePreviewMute()
        if (!commit) {
            // 取消、切集或会话结束：落定作废，吞掉的暂停回声在这里收场。
            settleIgnoredPauseEcho()
            clearLandingSeek()
            return
        }
        // 会话已结束：没有落定可等，吞掉的暂停回声在这里收场。
        if (!active) {
            settleIgnoredPauseEcho()
            return
        }
        // 预览落定的加载期闸门：会推走本代的续播序号，落定等不到回执；外部跳转照常下发。
        // 吞掉的暂停回声在这里清掉，新加载由自己接管引擎。
        if (!external && loadPhase != LoadPhase.None) {
            settleIgnoredPauseEcho()
            return
        }
        val target: Long
        val seekId: Long
        if (commitTarget != null) {
            target = commitTarget
            // 外部跳转与已下发目标完全相同时复用那一跳：同一目标再下发一次会让画面先闪一下。
            seekId = issued?.takeIf { it.first == target }?.second ?: engine.seekTo(target).seekId
        } else {
            // 松手一律不补发：没有已下发目标就没有落点，只收尾，不改写与预览无关的播放状态。
            val landing = issued ?: run {
                settleIgnoredPauseEcho()
                return
            }
            target = landing.first
            seekId = landing.second
        }
        clearRestoreHoldOnUserAction()
        // 用户主动跳转后不再算停在片尾。
        pausedAtEpisodeEnd = false
        // 外部跳转改写这一代加载的落点：就绪时进度从它开始，不回到加载起点。
        if (external && loadPhase != LoadPhase.None) generation?.noteLoadStartPosition(target)
        landSeek(target, seekId, fromPreview = commitTarget == null)
    }

    /**
     * 登记落定：进度先停在目标上，等播放核心回报这一跳已执行后再放开。
     * 复用的那一跳此前已经回报过执行时，落定当场结算。
     */
    private fun landSeek(targetMillis: Long, seekId: Long, fromPreview: Boolean) {
        lastIssuedSeekTargetMillis = targetMillis
        playedPositionMillis = targetMillis
        _progress.value = PlaybackProgress(targetMillis, _progress.value.durationMillis)
        pendingLanding = LandingSeek(seekId, targetMillis, fromPreview)
        if (lastExecutedSeekId == seekId) settleLanding()
    }

    /** 落定结算：只决定画面；声音已在收尾时恢复，seek 不做淡入，再按进程级序号通知界面撤掉保持值。 */
    private fun settleLanding() {
        val landing = pendingLanding ?: return
        pendingLanding = null
        // 预览期间吞掉的暂停回声在这里收尾：原本在播放就让引擎接着播。
        settleIgnoredPauseEcho()
        _seekSettlement.value = SeekSettlement(settlementIds.incrementAndGet(), landing.targetMillis)
    }

    /**
     * 吞掉的 keep-open 暂停回声在这里收场：清标志；
     * 播放意图仍为播放且没有新加载接管引擎时恢复播放。
     */
    private fun settleIgnoredPauseEcho() {
        if (!ignoredPauseEcho) return
        ignoredPauseEcho = false
        if (active && loadPhase == LoadPhase.None && !paused) engine.resume()
    }

    /** 放弃等待中的落定：新拖动、新加载或停止后不再保留；静音由调用路径统一恢复。 */
    private fun clearLandingSeek() {
        pendingLanding = null
    }

    /** 预览静音：整段拖动只静音一次，逐次 seek 各自淡入会造成断续爆音。 */
    private fun acquirePreviewMute() {
        if (previewMuted) return
        previewMuted = true
        syncAudioMute()
    }

    /** 恢复预览静音：落定执行完、预览被取消或会话结束时都只能经由这里恢复。 */
    private fun releasePreviewMute() {
        if (!previewMuted) return
        previewMuted = false
        syncAudioMute()
    }

    /**
     * 已下发的落定：认哪一跳 seek、界面落点（死区复用时两者可以不同），
     * 以及是否来自预览。播完判定只拦预览来源的落定。
     */
    private class LandingSeek(
        val seekId: Long,
        val targetMillis: Long,
        val fromPreview: Boolean,
    )

    /** 预览 seek 只在正常播放中下发；加载阶段与时长未知时保持原行为。 */
    private fun previewSeekAllowed(): Boolean =
        loadPhase == LoadPhase.None &&
            playedDurationMillis > 0L &&
            (_state.value == PlaybackState.Playing || _state.value == PlaybackState.Paused)

    /** 预览中，或预览来源的落定还没执行完：播完判定与引擎暂停回声都要让路。 */
    private fun previewLandingInFlight(): Boolean =
        _seekPreviewMillis.value != null || pendingLanding?.fromPreview == true

    fun setDecodeMode(mode: DecodeMode) {
        _decodeMode.value = mode
        engine.setDecodeMode(mode)
    }

    fun toggleDecodeMode() {
        setDecodeMode(if (_decodeMode.value == DecodeMode.Hardware) DecodeMode.Software else DecodeMode.Hardware)
    }

    fun setLoopMode(mode: LoopMode) {
        _loopMode.value = mode
    }

    /** 按顺序播放 → 列表循环 → 单集循环轮换。 */
    fun cycleLoopMode() {
        setLoopMode(
            when (_loopMode.value) {
                LoopMode.Sequential -> LoopMode.ListLoop
                LoopMode.ListLoop -> LoopMode.SingleLoop
                LoopMode.SingleLoop -> LoopMode.Sequential
            },
        )
    }

    fun setAutoPlayNext(enabled: Boolean) {
        _autoPlayNext.value = enabled
    }

    fun setResumeMode(mode: ResumeMode) {
        _resumeMode.value = mode
    }

    /** 显示内嵌字幕轨道 [trackId]；外挂字幕随之停显。 */
    fun selectEmbeddedSubtitle(trackId: Int) {
        if (!active) return
        applySubtitleSelection(SubtitleSelection.Embedded(trackId))
    }

    /** 显示外挂字幕 [location]；内嵌字幕随之停显。 */
    fun selectExternalSubtitle(location: String) {
        if (!active) return
        applySubtitleSelection(SubtitleSelection.External(location))
    }

    /** 关闭字幕显示。 */
    fun disableSubtitles() {
        if (!active) return
        applySubtitleSelection(SubtitleSelection.Off)
    }

    override fun onMediaLoaded(targetUrl: String?, loadToken: Int, hasVideo: Boolean) {
        if (!active) return
        // 只有当前代际的回调才算数：被放弃目标的迟到 FILE_LOADED 不改画面、不放声。
        val current = generation ?: return
        if (!current.accepts(loadToken, targetUrl)) return
        current.noteMediaLoaded(hasVideo)
        settlePresentation()
        when (loadPhase) {
            LoadPhase.Initial -> {
                applyResumePosition()
                applyStartSubtitles(loadTargetIndex)
                finishLoadWithoutSurface()
            }
            LoadPhase.Switching -> {
                // 加载完成只进事件时间线，不算进展：加载完却不出帧正是要判失败的情形。
                noteLoadCompleted()
                applyResumePosition()
                applyStartSubtitles(loadTargetIndex)
                finishLoadWithoutSurface()
            }
            LoadPhase.Restoring -> {
                applyStartSubtitles(_currentIndex.value)
                // 从片尾恢复没有可等待的首帧：文件打开即就绪，保持黑底暂停。
                if (restoreAtEndOfEpisode) {
                    finishReady(LoadPhase.Restoring)
                } else {
                    finishLoadWithoutSurface()
                }
            }
            LoadPhase.Pending, LoadPhase.None -> Unit
        }
    }

    /**
     * 首帧可显示后才算就绪。播放中加载以 PLAYBACK_RESTART 为准；
     * 暂停态只有 VIDEO_RECONFIG，它可能早于首帧上屏，切集要等播放位置真正前进才算数。
     * 续播位置未查明时不能判定就绪；发出续播 seek 后只认序号不小于该 seek 的信号，
     * 就绪判定按加载代际与该代序号，不与 seekId 混用。
     * 真正就绪时才停掉缓冲计时；等待出帧不设独立短超时。
     */
    override fun onFirstFrameReady(
        needsFrameConfirmation: Boolean,
        targetUrl: String?,
        seekSerial: Int,
        loadToken: Int,
    ) {
        if (!active || !mediaLoaded) return
        // 同一 URL 重载时只有当前代际的信号有效；旧集的迟到回执不得抬高本代的 seek 回执基线。
        val current = generation ?: return
        if (!current.accepts(loadToken, targetUrl)) return
        // 目标已确认会出画面，画面却可能还没上屏：这里不撤屏上的旧帧。
        // 记下接管与时刻：失败行据此区分「解不出帧」与「帧出了没上屏」，
        // 载体在此之后回报的帧才算归属本次加载。
        current.noteOutputLive(guardElapsed.elapsedMillis())
        settleCarrierFrameAwaitingOutput()
        val phase = loadPhase
        if (phase == LoadPhase.None) return
        // 目标首帧已可显示：切集比例当场换新，不等续播位置查明与续播 seek 的就绪门控。
        if (!needsFrameConfirmation && phase == LoadPhase.Switching) adoptTargetFrameOnContentSignal()
        if (!resumeLookupDone) {
            // 期间若已收到无需确认的首帧，它是更强的信号，不能被后续重配覆盖。
            if (deferredReadyNeedsFrame != false) current.deferReady(needsFrameConfirmation)
            return
        }
        if (seekPendingForReady) {
            // 不早于续播那一跳的命令序号才算数：更早的信号不能就绪，之后的 seek 也照常接受。
            if (seekSerial < requiredSeekSerial) return
            current.settleResumeSeek()
        }
        handleReadySignal(phase, needsFrameConfirmation)
    }

    /**
     * 播放核心回报一条 seek 已执行：只有本代自己下发的那一跳才算数。
     * 旧代或已被覆盖的旧跳的回执直接丢弃，既不结算，也不改写本代的执行身份。
     */
    override fun onSeekExecuted(seekId: Long, targetMillis: Long) {
        if (seekId != pendingLanding?.seekId && seekId != lastPreviewSeekId) return
        lastExecutedSeekId = seekId
        if (pendingLanding?.seekId != seekId) return
        settleLanding()
    }

    /**
     * 就绪判定：无需确认的首帧可直接算数；暂停态信号不能证明画面已上屏。
     * 切集目标此时开始播放，切集本身由首帧上屏或位置前进结束；屏幕上的旧画面留到真正出帧。
     * 恢复与首次打开没有可等待的播放推进，按文件就绪收尾。
     */
    private fun handleReadySignal(phase: LoadPhase, needsFrameConfirmation: Boolean) {
        if (!needsFrameConfirmation) {
            // 首帧已可显示：切集起点的旧画面到此撤掉、比例同时换新。
            adoptTargetFrameOnContentSignal()
            // 强信号本身就是一条进展，也是「帧已上屏」的证据：不再排等新帧窗口。
            noteLoadProgress(LoadProgress.FirstFrame)
            finishReady(phase, frameConfirmed = true)
            return
        }
        if (!rendersPicture) {
            // 没有可渲染画面：文件已加载即视为就绪，回前台由 Surface 重挂恢复画面。
            finishReady(phase)
            return
        }
        if (phase == LoadPhase.Switching) {
            if (paused) {
                // 切集中用户又暂停：按暂停收尾；暂停态就绪即撤旧帧，直接露新集首帧。
                finishReady(phase)
                return
            }
            // 手动切集完成后自动播放；起播后由首帧上屏或位置前进结束切集。
            switchPlaybackStarted = true
            resumeEngineForSwitch()
            return
        }
        finishReady(phase)
    }

    /** Surface 不可渲染时，任何阶段的加载都以文件加载完成作为就绪。 */
    private fun finishLoadWithoutSurface() {
        val phase = loadPhase
        if (phase == LoadPhase.None) return
        if (rendersPicture) return
        if (!mediaLoaded || !resumeLookupDone) return
        finishReady(phase)
    }

    /** 条件满足时补处理续播查询期间暂存的首帧信号。 */
    private fun evaluateDeferredReady() {
        val deferred = deferredReadyNeedsFrame ?: return
        val phase = loadPhase
        if (phase == LoadPhase.None) return
        if (!mediaLoaded || !resumeLookupDone || seekPendingForReady) return
        generation?.takeDeferredReady()
        handleReadySignal(phase, deferred)
    }

    private fun finishReady(phase: LoadPhase, frameConfirmed: Boolean = false) {
        when (phase) {
            LoadPhase.Initial -> finishInitialLoad()
            LoadPhase.Switching -> finishSwitch(frameConfirmed)
            LoadPhase.Restoring -> finishRestore()
            LoadPhase.Pending, LoadPhase.None -> Unit
        }
    }

    /** 加载相关事件到达。 */
    override fun onLoadActivity(activity: LoadActivity, loadToken: Int?) {
        // 旧代际的加载事件迟到：既不算进展，也不刷新等新帧窗口。
        if (loadToken != null && loadToken != expectedLoadToken) return
        // 控制器自身 resume 产生的 PLAYBACK_RESTART 不是新的加载：不刷新等新帧窗口。
        if (resumeActivityGate.shouldIgnore(activity, loadToken)) return
        // 加载事件不是进展、也不给看护续期：三个阶段都按同一条累计时长判。
        if (loadPhase == LoadPhase.Switching) restartPendingFrameWindow()
    }

    /**
     * 新画面已真正输出到 Surface：加载就绪后播放位置前进，或 Surface 重挂后再次前进。
     * 片尾恢复的黑底由 [finishRestore] 保持或撤掉。
     */
    override fun onFramePresented(loadToken: Int) {
        if (!active) return
        confirmFrame(loadToken)
    }

    /**
     * 新帧确认：结束等待中的就绪或 Surface 恢复。
     * 迟到或旧加载的帧不能提前结束等待。
     */
    private fun confirmFrame(loadToken: Int) {
        val current = generation ?: return
        if (!current.accepts(loadToken, null)) return
        // 引擎回报本次加载出了一帧：载体在此之后回报的帧才算归属本次加载。
        current.noteOutputLive(guardElapsed.elapsedMillis())
        settleCarrierFrameAwaitingOutput()
        if (awaitingSurfaceFrame) {
            cancelSurfaceRestore()
            diagnostics.log("Surface 恢复: 新帧已上屏")
        }
        // 首个新帧上屏也是一条进展：切集已经开始出画面，不再重试或判失败。
        noteLoadProgress(LoadProgress.FirstFrame)
        confirmTargetFrame()
    }

    /**
     * 目标帧已上屏：屏上换成当前加载的画面，比例同时换新；等新帧的窗口到此结束。
     * 切集仍在进行时这就够了，直接按就绪收尾。
     */
    private fun confirmTargetFrame() {
        adoptTargetFrameOnContentSignal()
        if (switchFramePending) clearPendingSwitchFrame()
        if (loadPhase == LoadPhase.Switching) finishReady(LoadPhase.Switching, frameConfirmed = true)
    }

    /**
     * 内容信号推进屏上的画面：只在屏上已有可沿用的旧画面时换成目标画面。
     * 屏上没有画面（黑底等首帧）时不在这里撤黑，撤黑只认画面载体的「画面已就位」。
     */
    private fun adoptTargetFrameOnContentSignal() {
        if (screenFrame != ScreenFrame.Origin) return
        adoptTargetFrame()
    }

    /**
     * 屏上换成当前加载的画面，比例同时换新。
     * 打开交接也在这一刻解除静音并重新下发淡入（出画面即放声）。
     */
    private fun adoptTargetFrame() {
        carrierFrameAwaitingAspect = false
        carrierFrameAwaitingOutput = false
        generation?.showTargetFrame()
        releaseOpeningAudio()
        settlePresentation()
    }

    override fun onPauseChanged(paused: Boolean) {
        if (!active) return
        when (loadPhase) {
            // 首次加载、切集、恢复与打开交接期间的引擎回声都不算播放意图：意图只由用户按键改写。
            LoadPhase.Initial, LoadPhase.Switching, LoadPhase.Restoring, LoadPhase.Pending -> Unit
            LoadPhase.None -> {
                // keep-open 播完后引擎会回一条暂停：预览与预览落定期间这不是用户意图，不能压状态。
                if (paused && previewLandingInFlight()) {
                    ignoredPauseEcho = true
                    return
                }
                this.paused = paused
                updateState(if (paused) PlaybackState.Paused else PlaybackState.Playing)
            }
        }
    }

    override fun onPlaybackFailed(loadToken: Int, errorText: String?) {
        // 取消、改目标或打开交接之后，旧目标迟到的失败不能改变当前阶段，也不提示。
        val current = generation ?: return
        if (!current.accepts(loadToken, null)) return
        // 换传输准备中的重复回调（同一次失败可能回两条）不再起第二次。
        if (transportSwitchInFlight) return
        // 本地传输失效先换传输，不占普通重发；网络／服务器终态与业务失败交给既有收尾。
        if (recoverTransport(errorText)) return
        if (!active || !loadGuardPhase()) {
            handleLoadFailure(errorText = errorText)
            return
        }
        // 重发准备中的重复回调（同一次失败可能回两条）不再触发第二次重发或提前判失败。
        if (retryInFlight) return
        // 读到失败前已经出现进展：本轮不能重发，直接按播放核心报错收尾，保留错误文本与失败来源，
        // 否则会停在加载且没有提示。
        if (hasLoadProgress()) {
            handleLoadFailure(errorText = errorText)
            return
        }
        if (guardRetried) {
            handleLoadFailure(errorText = errorText)
            return
        }
        // 播放核心对打开失败、读失败与解码失败只回同一条失败信号，控制层不按错误文本自造分类：
        // 加载阶段的失败统一先重发一次，第二次再按失败收尾。
        retryLoad(errorText)
    }

    override fun onPlaybackEnded(loadToken: Int) {
        if (!active) return
        val current = generation ?: return
        // 打开交接窗口内旧会话自然播完：只记片尾事实，退出时按片尾处理；不触发连播。
        if (
            current.isHandoverPending &&
            current.handoverLoadToken == loadToken &&
            loadToken != NO_LOAD_TOKEN
        ) {
            current.noteHandoverEndedAtEpisode()
            diagnostics.log { "播放结束: 打开交接期间旧会话播完" }
            return
        }
        // 只看当前代际的自然播完标记；旧目标的迟到结束与 keep-open 自动暂停的回声都不能把播完吞掉。
        if (!current.accepts(loadToken, null) || loadPhase != LoadPhase.None) return
        // 片尾恢复的黑底不重复触发连播，等用户操作或新加载。
        if (holdBlack) return
        // 预览 seek 或预览来源的落定还没执行完都不算播完：切集会打断拖动，
        // 落定的 seek 会把播放带离片尾；普通 seek 落到片尾照常连播。
        if (previewLandingInFlight()) {
            diagnostics.log { "播放结束: 预览或落定中，不触发连播" }
            return
        }
        diagnostics.log { "播放结束: ${currentMedia()?.name ?: ""}" }
        if (_sleepTimerState.value == SleepTimerState.EndOfEpisode) {
            _sleepTimerState.value = SleepTimerState.Off
            _sleepTimerOption.value = null
            pausedAtEpisodeEnd = true
            // 暂停在片尾：当前目标不再被读取。
            settleExplicitIntent(PlaybackState.Paused)
            return
        }
        // 自然播完后的下一集与手动切集共用同一条切换路径。
        when {
            _loopMode.value == LoopMode.SingleLoop ->
                playIndex(_currentIndex.value, originAtEnd = true, source = LoadTrigger.EndOfEpisode)
            !_autoPlayNext.value -> endSession()
            _currentIndex.value < _playlist.value.lastIndex ->
                playIndex(_currentIndex.value + 1, originAtEnd = true, source = LoadTrigger.EndOfEpisode)
            _loopMode.value == LoopMode.ListLoop ->
                playIndex(0, originAtEnd = true, source = LoadTrigger.EndOfEpisode)
            else -> endSession()
        }
    }

    /** 顺序播完且不再继续：结束会话，播放键可重开当前文件。 */
    private fun endSession() {
        clearPendingSwitchFrame()
        generation?.setQuietBlack(false)
        // 会话结束：恢复播放由播放键重开，这里只收起预览、静音与吞掉的暂停回声。
        active = false
        // 播完停在末帧：意图是暂停，播放键据此重开当前文件。
        paused = true
        endSeekPreview(commit = false)
        // 播到结束：当前目标不再被读取。
        settleExplicitIntent(PlaybackState.Ended)
    }

    /** 用户恢复播放操作：解除片尾黑底，并允许后续失败重新提示。 */
    private fun clearRestoreHoldOnUserAction() {
        if (loadPhase != LoadPhase.None) return
        generation?.setHoldBlack(false)
        settlePresentation()
        switchFailureReported = false
    }

    override fun onPositionChanged(positionMillis: Long, durationMillis: Long) {
        if (!active) return
        // 预览 seek 挪动的位置不是用户落定的播放位置：不推进度、不落库。
        if (_seekPreviewMillis.value != null) return
        // 落定 seek 未执行完：位置可能还是 seek 前后的旧样本，进度停在目标上不回跳。
        if (pendingLanding != null) return
        // 加载中的位置属于新文件，切集时不能覆盖原片保留的进度；时长要留下供就绪初始化。
        if (loadPhase != LoadPhase.None) {
            if (mediaLoaded && durationMillis > 0) generation?.noteLoadDuration(durationMillis)
            // 位置真的往前走：这是“目标帧已上屏”的证据，首次打开与切集都到此收尾。
            // 续播查询与续播 seek 未完成时不算：那时的位置还可能是加载前的旧样本。
            val positionEvidence = loadGuardPhase() && mediaLoaded && resumeLookupDone &&
                !seekPendingForReady && positionMillis > loadStartPositionMillis
            if (positionEvidence) {
                noteLoadProgress(LoadProgress.PositionAdvanced)
                confirmTargetFrame()
            }
            return
        }
        playedPositionMillis = positionMillis
        playedDurationMillis = durationMillis
        // 播放位置已经到达滚轮落点：这个目标不再是基数，下一格从当前播放位置起算。
        if (lastIssuedSeekTargetMillis?.let { abs(positionMillis - it) <= PREVIEW_SEEK_DEAD_ZONE_MILLIS } == true) {
            lastIssuedSeekTargetMillis = null
        }
        _progress.value = PlaybackProgress(positionMillis, durationMillis)
        val media = currentMedia() ?: return
        if (reachedEnd()) {
            if (watchedToEnd) return
            watchedToEnd = true
            scope.launch { progressStore.clear(media.location) }
        } else {
            savePosition(media)
        }
    }

    /** 倒计时到点：只暂停会话，不退出播放页。 */
    private fun pauseOnSleepTimerElapsed() {
        sleepTimerJob = null
        _sleepTimerState.value = SleepTimerState.Off
        _sleepTimerOption.value = null
        if (!active) return
        paused = true
        engine.pause()
        settleExplicitIntent(PlaybackState.Paused)
    }

    /** 播放已停在当前文件的末尾：位置到结尾，或文件播完时被定时暂停。 */
    private fun stoppedAtEndOfEpisode(): Boolean =
        _state.value == PlaybackState.Paused && (pausedAtEpisodeEnd || reachedEnd())

    /** 当前媒体条目；会话没打开媒体时为 null。 */
    private fun currentMedia(): MediaFile? = _playlist.value.getOrNull(_currentIndex.value)

    /** 位置是否到了文件结尾：时长未知时不算。 */
    private fun reachedEnd(): Boolean =
        playedDurationMillis > 0 && playedPositionMillis >= playedDurationMillis - END_TOLERANCE_MILLIS

    /** 首次打开就绪：撤掉缓冲指示，按暂停意图进入播放或暂停。 */
    private fun finishInitialLoad() {
        if (loadPhase != LoadPhase.Initial) return
        logLoadSucceeded()
        generation?.markReady()
        // 打开交接的新目标加载完成（没有视频轨或后台无画面时不会有出帧）：到这里才放声。
        releaseOpeningAudio()
        endBufferingIndicator()
        cancelLoadGuard()
        // 暂停态续播没有后续位置事件，用加载目标位置与已知时长初始化。
        val duration = readyDuration()
        playedPositionMillis = loadStartPositionMillis
        playedDurationMillis = duration
        _progress.value = PlaybackProgress(loadStartPositionMillis, duration)
        updateState(if (paused) PlaybackState.Paused else PlaybackState.Playing)
    }

    /** 切集就绪：加载阶段结束，撤黑等目标自己的帧上屏，进度从新文件开始。 */
    private fun finishSwitch(frameConfirmed: Boolean) {
        if (loadPhase != LoadPhase.Switching) return
        logLoadSucceeded()
        generation?.markReady()
        // 切集接管成功：原目标不再被读取，此刻移出保留集合。
        retainSources()
        // 切集就绪（打开交接被切集接管的路径同样到此放声）。
        releaseOpeningAudio()
        endBufferingIndicator()
        cancelLoadGuard()
        _switching.value = false
        // 只有在没拿到「帧已上屏」的证据时才保留原片信息，由等新帧窗口兜底；
        // 强信号（首帧可显示）、位置前进与屏上已经是本次加载的帧都算已上屏，不再排那条窗口。
        switchFramePending = generationTargetHasVideo && !frameConfirmed && screenFrame != ScreenFrame.Target
        if (!switchFramePending) {
            switchOriginIndex = NO_MEDIA
            switchOriginEnded = false
        }
        // 暂停态没有更靠后的出帧信号：就绪即用目标帧替换屏上的旧画面。
        if (paused && foreground && rendersPicture && screenFrame == ScreenFrame.Origin) {
            generation?.showTargetFrame()
        }
        // 撤黑不在这里发生：内容信号只到就绪，画面只认载体归属本次加载的帧。
        settlePresentation()
        val duration = readyDuration()
        playedPositionMillis = loadStartPositionMillis
        playedDurationMillis = duration
        _progress.value = PlaybackProgress(loadStartPositionMillis, duration)
        if (paused) {
            switchPlaybackStarted = false
            updateState(PlaybackState.Paused)
        } else {
            if (!switchPlaybackStarted) resumeEngineForSwitch()
            switchPlaybackStarted = false
            updateState(PlaybackState.Playing)
        }
        // 状态已就绪但新帧还没上屏：从这里开始算等新帧的窗口；看护已经收尾，不会两套并行。
        if (switchFramePending) {
            restartPendingFrameWindow()
            armSwitchFrameWatchdog()
        } else {
            endPendingFrameWatchdog()
        }
    }

    /** 控制器自身 resume：只忽略同一加载令牌的 PLAYBACK_RESTART 回声，不刷新等新帧窗口。 */
    private fun resumeEngineForSwitch() {
        if (loadPhase == LoadPhase.Switching) resumeActivityGate.onResume(expectedLoadToken)
        engine.resume()
    }

    /** 等新帧窗口的计时条件：只在前台且有可渲染 Surface 时累积。 */
    private fun loadTimingAllowed(): Boolean = foreground && rendersPicture

    /** 当前阶段是否由加载看护裁决：首次打开、切集与恢复原片共用同一套计时。 */
    private fun loadGuardPhase(): Boolean =
        loadPhase == LoadPhase.Initial || loadPhase == LoadPhase.Switching || loadPhase == LoadPhase.Restoring

    /**
     * 前后台与 Surface 上报驱动这里：加载看护照常累计，只重排等新帧窗口。
     * 退后台不是挂起的理由——后台没有进展就由看护照常判失败，
     * 后台正常播放时靠「播放位置前进」算进展。
     */
    private fun updateLoadTimers() {
        armLoadGuard()
        updatePendingFrameTimer()
    }

    /**
     * 开始一次加载的计时：累计运行时长从零起算。
     * [newSwitch] 为真表示新的一次加载（首次打开或新切集）：事件时间线一并重置。
     * 目标前移时为假：保留事件时间线，但计时与重试预算都以最近一次目标重新起算。
     */
    private fun beginLoadGuard(newSwitch: Boolean) {
        // 上一轮的看护计时（例如恢复原片那条）不能留到这次加载里：先撤掉再重新排。
        guardJob?.cancel()
        guardJob = null
        // 计时与重发预算都以最近一次目标重新起算。
        generation?.beginGuardTracking(newSwitch)
        guardElapsed.reset()
        guardElapsed.start()
        armLoadGuard()
    }

    /**
     * 按累计运行时长排下一次看护。到点时按同一累计值再判一次，
     * 不存在用墙上时钟重算剩余。
     */
    private fun armLoadGuard() {
        if (guardJob != null) return
        if (!active || !loadGuardPhase()) return
        if (hasLoadProgress()) return
        guardElapsed.start()
        val waitMillis = LOAD_FAIL_DELAY_MILLIS - guardElapsed.elapsedMillis()
        if (waitMillis <= 0L) {
            onLoadGuardTick()
            return
        }
        guardJob = scope.launch {
            try {
                delay(waitMillis)
                val runningJob = coroutineContext[Job]
                if (guardJob === runningJob) guardJob = null
                onLoadGuardTick()
            } finally {
                val runningJob = coroutineContext[Job]
                if (guardJob === runningJob) guardJob = null
            }
        }
    }

    /** 看护到点：累计时长没走到 10 秒就重排，走到了才判失败。 */
    private fun onLoadGuardTick() {
        if (!active || !loadGuardPhase()) return
        if (hasLoadProgress()) return
        if (guardElapsed.elapsedMillis() < LOAD_FAIL_DELAY_MILLIS) {
            armLoadGuard()
            return
        }
        failLoadWithoutProgress()
    }

    /**
     * 失败后重发：丢弃字节源，以同一目标、同一位置重发加载，只重发一次；
     * 首次打开、切集与恢复原片同一条路径。暂停意图、目标索引与进度意图都不动；
     * 判失败仍从这次目标开始算，不因重发顺延。
     * 丢弃期间目标前移、加载结束或已出现进展时这一轮作废：不记重发次数，也不写重发日志。
     * [errorText] 是触发重发的失败文本，作废时按播放核心报错收尾用。
     */
    private fun retryLoad(errorText: String?) {
        if (retryInFlight || guardRetried) return
        val media = _playlist.value.getOrNull(loadTargetIndex) ?: return
        val phase = loadPhase
        val token = expectedLoadToken
        val serial = generation?.beginRetryAttempt() ?: return
        scope.launch {
            // 只有真的丢弃了源才记一次重建；出口不可用或抛异常都按未丢弃处理。
            val discarded = runCatching { loadSourceDiscard() }.getOrDefault(false)
            // 丢弃期间目标被前移、加载已结束或已被取消：这一轮重发作废。
            if (!active || loadPhase != phase || expectedLoadToken != token) {
                finishRetry(serial)
                return@launch
            }
            // 丢弃期间刚到的新帧或位置前进不能被重发冲掉：按播放核心报错收尾，不能停在加载。
            if (hasLoadProgress()) {
                finishRetry(serial)
                handleLoadFailure(errorText = errorText)
                return@launch
            }
            // 到这里才真的重发：重发次数、时刻与日志都在这一刻记。
            generation?.noteRetryIssued(guardElapsed.elapsedMillis())
            generation?.noteSourceDiscarded(discarded)
            diagnostics.log {
                "加载重发: ${media.name} | 触发时刻: ${loadRetriedAtMillis}ms | " +
                    "阶段: ${loadPhaseLabel(phase)} | 已观察到: ${loadEventTimeline()}"
            }
            finishRetry(serial)
            reloadTarget(media, phase)
        }
        // 重发不重启计时：判失败仍是同一条累计时长上的 10 秒。
        armLoadGuard()
    }

    /** 只有当前代的重发准备才能清在途标记：被替代的旧协程不能抹掉新目标刚置的标记。 */
    private fun finishRetry(serial: Int) {
        generation?.finishRetryAttempt(serial)
    }

    /**
     * 以同一目标重发加载：不换索引、不改暂停意图、不重置进度。
     * 重发前丢弃在途加载代际，否则旧代的加载完成会被配给旧令牌而丢弃，重试等于没做。
     *
     * 三个分支都走 [PlaybackEngine.start]，按新目标重发：视口下发额度复位，几何等本次重配读到尺寸后再判。
     */
    private fun reloadTarget(media: MediaFile, phase: LoadPhase) {
        engine.discardInFlightLoads()
        // 上一轮若已 resume 过，新加载要按就绪流程重新放行，不能跳过。
        switchPlaybackStarted = false
        loadGeneration++
        resetSeekForNewLoad()
        when (phase) {
            // 恢复原片重发仍从原位置打开，按原位置起播：不查续播位置，否则会跳回上次进度。
            LoadPhase.Restoring -> {
                val token = engine.start(
                    media.playbackLocation,
                    paused = true,
                    startPositionMillis = switchOriginPositionMillis,
                )
                generation?.beginAttempt(token)
            }
            // 首次打开重发按当前暂停意图起播：用户中途按过暂停就保持暂停。
            LoadPhase.Initial -> {
                val token = engine.start(media.playbackLocation, paused = paused)
                generation?.beginAttempt(token)
                engine.fadeInAudio(FADE_IN_MILLIS)
                lookUpResumePosition(loadTargetIndex, media)
            }
            // 切集重发仍以暂停开始，就绪后再按暂停意图起播。
            else -> {
                val token = engine.start(media.playbackLocation, paused = true)
                generation?.beginAttempt(token)
                lookUpResumePosition(loadTargetIndex, media)
            }
        }
    }

    /** 看护到点仍无进展：各阶段按原有失败收尾，提示都由 [handleLoadFailure] 统一发。 */
    private fun failLoadWithoutProgress() {
        if (!active || !loadGuardPhase()) return
        // 本地传输失效先换传输：换完重新给一次完整看护，不在恢复前判失败。
        if (recoverTransport(null)) return
        handleLoadFailure(LoadFailureSource.NoProgress)
    }

    /**
     * 换传输恢复：故障目标的本地传输失效按真实目标与位置重载。
     * 返回是否由传输恢复接手；没有分类说明不是传输失败，交给既有重发与失败收尾。
     */
    private fun recoverTransport(errorText: String?): Boolean {
        if (!active) return false
        val media = _playlist.value.getOrNull(loadTargetIndex) ?: return false
        val classification = classifyPlaybackFailure(media.location) ?: return false
        if (classification == PlaybackTransportFailure.Unreachable) {
            generation?.noteTransportResult("网络／服务器终态")
            diagnostics.log {
                "传输恢复放弃: ${media.name} | 分类: 网络／服务器故障 | 连续换传输: $transportSwitches 次"
            }
            return false
        }
        if (transportSwitches >= MAX_TRANSPORT_SWITCHES) {
            stopRecoverable(media)
            return true
        }
        switchTransport(media, errorText)
        return true
    }

    /**
     * 换传输：丢弃失效字节源后按真实目标与位置重新加载，再重置一次完整看护。
     * 重发预算不因换传输刷新：换传输不与非传输失败的普通重发叠加。
     */
    private fun switchTransport(media: MediaFile, errorText: String?) {
        val phase = loadPhase
        val token = expectedLoadToken
        // 结果要等新传输真的恢复或再失败才写，先清掉上一条。
        generation?.beginTransportSwitch()
        transportSwitchInFlight = true
        diagnostics.log {
            "传输恢复: ${media.name} | 阶段: ${loadPhaseLabel(phase)} | 第 $transportSwitches 次 | " +
                "分类: 本地 SMB 传输失效 | 真实目标: ${media.playbackLocation} | " +
                "失败来源: ${errorText ?: "无进展超时"}"
        }
        scope.launch {
            val discarded = runCatching { loadSourceDiscard() }.getOrDefault(false)
            // 丢弃期间目标前移或加载已结束时这一轮作废，不另起一次加载。
            if (!active || loadPhase != phase || (phase != LoadPhase.None && expectedLoadToken != token)) {
                transportSwitchInFlight = false
                return@launch
            }
            transportSwitchInFlight = false
            generation?.noteSourceDiscarded(discarded)
            when (phase) {
                // 切集途中故障：真实目标还是这次切集的目标，按切集重发，位置由续播查询决定。
                LoadPhase.Switching -> reloadTarget(media, LoadPhase.Switching)
                LoadPhase.Initial -> reloadTarget(media, LoadPhase.Initial)
                // 播放中与恢复原片：真实位置就是当前播放位置。
                LoadPhase.None, LoadPhase.Restoring, LoadPhase.Pending -> resumeAfterTransportFailure(media)
            }
            restartLoadGuardClock()
        }
    }

    /** 换传输后重置一次完整看护：计时从头起算；重发预算不刷新。 */
    private fun restartLoadGuardClock() {
        guardJob?.cancel()
        guardJob = null
        guardElapsed.reset()
        guardElapsed.start()
        armLoadGuard()
    }

    /**
     * 播放中传输失效：保留真实目标与位置，按原位置重新加载，播放意图不变。
     * 允许短暂缓冲，不结束会话；目标帧回来后接着播。
     */
    private fun resumeAfterTransportFailure(media: MediaFile) {
        val targetIndex = loadTargetIndex
        val previous = generation
        val position = playedPositionMillis
        val keepBlack = holdBlack
        val current = newGeneration()
        // 换的是传输、不是新的一次加载：预算与新传输结果跟着同一个目标走。
        current.carryTransportBudgetFrom(previous)
        generation = current
        current.beginRestore(
            targetIndex = targetIndex,
            targetUrl = media.playbackLocation,
            screenFrame = previous?.screenFrame ?: ScreenFrame.None,
            originAspectRatio = previous?.originAspectRatio,
            holdBlack = keepBlack,
        )
        syncAudioMute()
        _switching.value = false
        _restoring.value = true
        restartFromStartAfterRestore = false
        current.noteLoadStartPosition(position)
        playedPositionMillis = position
        _progress.value = PlaybackProgress(position, playedDurationMillis)
        savedPositionMillis = position
        watchedToEnd = false
        pausedAtEpisodeEnd = false
        updateState(PlaybackState.Loading)
        settlePresentation()
        resetSeekForNewLoad()
        loadGeneration++
        current.beginAttempt(engine.start(media.playbackLocation, paused = true, startPositionMillis = position))
        retainSources()
    }

    /**
     * 换传输预算耗尽且仍是本地 SMB 异常：保留真实目标与位置，进入可恢复暂停／错误。
     * 不结束会话、不无限重试；用户按播放可重新加载当前目标。
     */
    private fun stopRecoverable(media: MediaFile) {
        generation?.noteTransportResult("仍是本地 SMB 异常")
        diagnostics.log {
            "传输恢复耗尽: ${media.name} | 连续换传输: $transportSwitches 次 | 新传输结果: 仍是本地 SMB 异常"
        }
        cancelLoadGuard()
        endPendingFrameWatchdog()
        _switching.value = false
        _restoring.value = false
        switchFramePending = false
        switchPlaybackStarted = false
        engine.pause()
        paused = true
        // 看护退出：真实目标与位置留在当前代际上，不回到原片。
        generation?.markReady()
        _playbackFailed.value = true
        updateState(PlaybackState.Paused)
        settlePresentation()
    }

    /**
     * 收到过目标接管视频输出的信号却等不到帧：撤掉屏上的帧并挂起黑底，
     * 回退时按黑底等原片重新出帧；一个接管信号都没有时不改屏上的画面事实。
     */
    private fun abandonFrameOnFailure() {
        if (!switchOutputLive) return
        generation?.abandonFrame()
        settlePresentation()
    }

    /**
     * 结束本轮看护计时：成功、失败、取消、目标前移与会话结束时都清掉。
     * 累计值保留到下一次加载再清零：切集结束后的等新帧失败行还要用它。
     */
    private fun cancelLoadGuard() {
        guardJob?.cancel()
        guardJob = null
    }

    /** 加载的进展只有两条：目标首帧上屏、播放位置前进。 */
    private fun hasLoadProgress(): Boolean =
        loadFirstFrameAtMillis != null || loadPositionAdvancedAtMillis != null

    /** 目标文件已打开：只记进事件时间线，本身不算进展。 */
    private fun noteLoadCompleted() {
        if (!loadGuardPhase()) return
        generation?.noteLoadCompleted(guardElapsed.elapsedMillis())
    }

    /** 记录一条进展：同类事件只记第一次，记到任一条就结束本轮看护。 */
    private fun noteLoadProgress(progress: LoadProgress) {
        // 真实进展说明换上的新传输确实能用，同时把连续换传输次数清零。
        generation?.noteTransportRecovered()
        if (!loadGuardPhase()) return
        val at = guardElapsed.elapsedMillis()
        when (progress) {
            LoadProgress.FirstFrame -> generation?.noteFirstFrame(at)
            LoadProgress.PositionAdvanced -> generation?.notePositionAdvanced(at)
        }
        guardJob?.cancel()
        guardJob = null
    }

    /**
     * 由 [updateLoadTimers] 调用：前台且有可渲染 Surface 时排等新帧窗口，否则停表。
     * 暂停不挂起，否则暂停态下等不到帧会一直停在旧画面或黑底。
     */
    private fun updatePendingFrameTimer() {
        if (loadTimingAllowed()) {
            armSwitchFrameWatchdog()
            return
        }
        pendingFrameJob?.cancel()
        pendingFrameJob = null
        pendingFrameElapsed.suspend()
    }

    /** 切集开始或收到新的加载事件：等新帧的窗口清零；切集期间只清零，不排它的计时。 */
    private fun restartPendingFrameWindow() {
        pendingFrameJob?.cancel()
        pendingFrameJob = null
        pendingFrameElapsed.reset()
    }

    /**
     * 切集结束但新帧还没上屏时才开始排等新帧窗口。加载看护在跑时不排：
     * 那段时间由看护统一裁决，避免两套计时同时生效。
     */
    private fun armSwitchFrameWatchdog() {
        if (pendingFrameJob != null) return
        if (!active || !switchFramePending) return
        if (loadGuardPhase()) return
        if (!loadTimingAllowed()) return
        pendingFrameElapsed.start()
        val waitMillis = NO_FRAME_WINDOW_MILLIS - pendingFrameElapsed.elapsedMillis()
        if (waitMillis <= 0L) {
            onSwitchFrameMissing()
            return
        }
        pendingFrameJob = scope.launch {
            try {
                delay(waitMillis)
                val runningJob = coroutineContext[Job]
                if (pendingFrameJob === runningJob) pendingFrameJob = null
                if (!active || !switchFramePending || !loadTimingAllowed()) return@launch
                if (pendingFrameElapsed.elapsedMillis() < NO_FRAME_WINDOW_MILLIS) {
                    armSwitchFrameWatchdog()
                    return@launch
                }
                onSwitchFrameMissing()
            } finally {
                val runningJob = coroutineContext[Job]
                if (pendingFrameJob === runningJob) pendingFrameJob = null
            }
        }
    }

    /** 等新帧窗口结束：不再等新帧，也不再把这次的等待算进下一轮。 */
    private fun endPendingFrameWatchdog() {
        pendingFrameJob?.cancel()
        pendingFrameJob = null
        pendingFrameElapsed.reset()
        resumeActivityGate.reset()
    }

    private fun onSwitchFrameMissing() {
        endPendingFrameWatchdog()
        if (!active || !switchFramePending) return
        val origin = _playlist.value.getOrNull(switchOriginIndex)
        if (origin == null) {
            switchFramePending = false
            return
        }
        logLoadFailure(LoadFailureSource.NoFrame, phase = LoadPhase.Switching)
        switchFailureReported = true
        switchFramePending = false
        _switching.value = true
        // 等新帧窗口耗尽：一律按黑底回退原片，撤黑等原片自己的帧。
        abandonFrameOnFailure()
        restoreOrigin()
        _playbackFailures.tryEmit(PlaybackFailure(entryGeneration, firstLoad = false))
    }

    /** 真正出帧或目标没有视频轨：无帧失败窗口结束。 */
    private fun clearPendingSwitchFrame() {
        endPendingFrameWatchdog()
        switchFramePending = false
        switchOriginIndex = NO_MEDIA
        switchOriginEnded = false
    }

    /**
     * 失败或取消切集：重新打开原视频，停在切集前的位置。
     * 恢复期按黑底等原片自己的帧；片尾自动切集保持黑底直到用户操作。
     */
    private fun restoreOrigin() {
        val originIndex = switchOriginIndex
        val origin = _playlist.value.getOrNull(originIndex)
        if (origin == null) {
            resetLoadState()
            // 原片条目没了：这次恢复不读任何目标。
            sourceRetain(emptySet())
            return
        }
        // 自然播完以显式标记为准；位置兜底覆盖手动切集恰好停在片尾的情况。
        restoreAtEndOfEpisode = switchOriginEnded ||
            (
                switchOriginDurationMillis > 0 &&
                    switchOriginPositionMillis >= switchOriginDurationMillis - END_TOLERANCE_MILLIS
                )
        // 片尾自动切集失败或取消不能续播：恢复期不沿用旧帧，按黑底等原片重新出帧。
        // 恢复一律保持暂停，所以只要这次切集来自片尾就挂黑底；无帧兜底已挂起时继续挂着。
        val keepBlack = holdBlack || switchOriginEnded
        val previous = generation
        // 恢复原片建立新代际：旧切集代际（含打开交接的静音）到此作废。
        val current = newGeneration()
        generation = current
        // 屏幕上停着的帧继续沿用：恢复期不重新铺黑，除非原来就是黑底。
        // 沿用哪一帧按屏上真实身份判：切集起点的旧画面还在，就按原片比例摆回；
        // 目标帧已上屏时原片画面已不在，改标成 Origin 会把原片比例套到目标帧上，
        // 因此撤帧铺黑，等原片重新出帧。
        val restoreFrame =
            if (previous?.screenFrame == ScreenFrame.Origin) ScreenFrame.Origin else ScreenFrame.None
        val restoreAspect =
            if (restoreFrame == ScreenFrame.Origin) previous?.originAspectRatio else null
        current.beginRestore(
            targetIndex = originIndex,
            targetUrl = origin.playbackLocation,
            screenFrame = restoreFrame,
            originAspectRatio = restoreAspect,
            holdBlack = keepBlack,
        )
        syncAudioMute()
        // 恢复原片：屏上旧画面还在就沿用它的比例；目标帧已接管时原片比例要等这次加载上报。
        _videoAspectRatio.value = restoreAspect
        restoreOriginBaseState() ?: return
        // 回退状态刚把「看过一遍」清掉：片尾恢复仍要按片尾记，退出时不再写回片尾附近的进度。
        watchedToEnd = restoreAtEndOfEpisode
        pausedAtEpisodeEnd = restoreAtEndOfEpisode
        loadGeneration++
        _restoring.value = true
        // 进入恢复阶段后再派生：恢复期同样铺黑，撤黑只认归属本次加载的帧。
        settlePresentation()
        // 恢复原片也走加载看护：读失败重发一次，10 秒无进展判失败。
        beginLoadGuard(newSwitch = true)
        engine.pause()
        // 从原位置直接打开，恢复后的首帧就是应显示的画面。
        resetSeekForNewLoad()
        current.beginAttempt(
            engine.start(
                origin.playbackLocation,
                paused = true,
                startPositionMillis = switchOriginPositionMillis,
            ),
        )
        // 恢复加载已经下发：失败的那个目标此刻才移出保留集合。
        retainSources()
    }

    /** 原视频重新出帧：撤掉黑底；恢复期间按过播放就继续，否则保持暂停。 */
    private fun finishRestore() {
        if (loadPhase != LoadPhase.Restoring) return
        logLoadSucceeded()
        // 片尾恢复没有可续播位置：用户按过播放就从 0 重开，不能在片尾 resume。
        val restoredAtEnd = restoreAtEndOfEpisode
        val restartFromStart = restartFromStartAfterRestore && restoreAtEndOfEpisode && !paused
        restartFromStartAfterRestore = false
        // 自动与手动切集都按黑底等目标帧；失败回退时同样等原片自己的帧。
        // 恢复到片尾时用户按过播放就从 0 重开，黑底随之解除。
        val blackHold = switchOriginEnded && paused
        generation?.markReady()
        // 恢复原片没有交接静音；这里统一出口，避免任何路径把静音留到恢复之后。
        releaseOpeningAudio()
        cancelLoadGuard()
        _switching.value = false
        _restoring.value = false
        switchOriginIndex = NO_MEDIA
        restoreAtEndOfEpisode = false
        switchOriginEnded = false
        switchFramePending = false
        endPendingFrameWatchdog()
        // 片尾没有可显示的首帧：直到下一次用户操作或新加载前保持黑底。
        generation?.setHoldBlack(blackHold)
        settlePresentation()
        // 普通恢复成功后允许后续真实失败重新提示；黑底期间保持去重到用户操作。
        if (!blackHold) switchFailureReported = false
        if (restartFromStart) {
            // 以新的加载从 0 开始，暂停意图已在用户操作时记为播放。
            playIndex(_currentIndex.value)
            return
        }
        if (paused) {
            updateState(PlaybackState.Paused)
            // 恢复后停在片尾：原片不再被读取，收尾时移出保留集合。
            if (restoredAtEnd) retainSources()
            // 后台切集失败回退原片：屏上已没有旧画面时补一帧，回前台不会停在纯黑暂停。
            restorePausedFrameIfNoPicture()
        } else {
            engine.resume()
            updateState(PlaybackState.Playing)
        }
    }

    /** 就绪时的时长：优先用加载期间上报的目标时长，否则保留最后一次已知的非零时长。 */
    private fun readyDuration(): Long =
        if (loadDurationMillis > 0) loadDurationMillis else playedDurationMillis

    /**
     * 加载失败或超时：按阶段收尾，切集中则回退原视频。
     * [source] 是失败来源，[errorText] 是播放核心给出的错误文本。
     */
    private fun handleLoadFailure(
        source: LoadFailureSource = LoadFailureSource.Core,
        errorText: String? = null,
    ) {
        if (!active) return
        when (loadPhase) {
            LoadPhase.Switching -> {
                logLoadFailure(source, errorText)
                switchFailureReported = true
                // 无进展收尾时目标可能已经接管过视频输出：旧帧不一定还在屏上，按黑底回退。
                if (source == LoadFailureSource.NoProgress) abandonFrameOnFailure()
                if (source != LoadFailureSource.Core) engine.discardInFlightLoads()
                restoreOrigin()
                _playbackFailures.tryEmit(PlaybackFailure(entryGeneration, firstLoad = false))
            }
            LoadPhase.Initial -> {
                logLoadFailure(source, errorText)
                _playbackFailed.value = true
                resetLoadState()
                active = false
                paused = true
                updateState(PlaybackState.Ended)
                // 清掉引擎里的失败残留，再次打开时不会撞上旧的 END_FILE。
                engine.stop()
                _playbackFailures.tryEmit(PlaybackFailure(entryGeneration, firstLoad = true))
            }
            LoadPhase.Restoring -> {
                logLoadFailure(source, errorText)
                _playbackFailed.value = true
                val reportFailure = !switchFailureReported
                resetLoadState()
                active = false
                paused = true
                updateState(PlaybackState.Ended)
                engine.stop()
                // 同一次切集只提示一次“播放失败”。
                if (reportFailure) _playbackFailures.tryEmit(PlaybackFailure(entryGeneration, firstLoad = false))
            }
            // 打开交接没有在途加载，不会有失败；保持现状。
            LoadPhase.Pending -> Unit
            // 播放中出错：引擎已卸载，按失败结束；播放键可重开当前文件。
            LoadPhase.None -> {
                // 片尾恢复后的 EOF 不再重复提示；等用户下一次操作或新加载。
                if (switchFailureReported) return
                logLoadFailure(source, errorText)
                _playbackFailed.value = true
                clearPendingSwitchFrame()
                // 会话就此结束：预览静音走同一出口恢复，不能把音频留在静音；
                // 吞掉的暂停回声也在结束时清掉，active 已为假，不再恢复播放。
                releasePreviewMute()
                active = false
                paused = true
                settleIgnoredPauseEcho()
                updateState(PlaybackState.Ended)
                _playbackFailures.tryEmit(PlaybackFailure(entryGeneration, firstLoad = false))
            }
        }
    }

    /** 失败来源；无帧超时、无进展超时与播放核心主动报错分开记录。 */
    private enum class LoadFailureSource { Core, NoFrame, NoProgress }

    /**
     * 加载失败的唯一汇总行：来源、累计运行时长、已观察到的事件与各自时刻、重发与字节源重建次数。
     * 首次打开、切集、恢复原片与播放中各阶段共用一套字段，按阶段字段区分。
     * 播放阶段的失败没有在跑的看护计时，省掉这几项，免得把重置后的 0ms 读成真实耗时。
     */
    private fun logLoadFailure(
        source: LoadFailureSource,
        errorText: String? = null,
        phase: LoadPhase = loadPhase,
    ) {
        val title = if (phase == LoadPhase.None) "播放失败" else "加载失败"
        val guardText = if (phase != LoadPhase.None) {
            "累计运行时长: ${guardElapsed.elapsedMillis()}ms | " +
                "事件: ${loadEventTimeline()} | 重发: ${if (guardRetried) "1 次" else "0 次"} | " +
                "字节源重建: ${byteSourceRebuildText()} | "
        } else {
            ""
        }
        diagnostics.log {
            "$title: ${loadLabel()} | 目标: ${loadTargetUrl ?: "-"} | 加载令牌: $expectedLoadToken | " +
                "阶段: ${loadPhaseLabel(phase)} | 来源: ${loadSource.label} | $guardText" +
                "Surface: ${surfaceText()} | 后台: ${backgroundText()} | " +
                "失败来源: ${failureSourceText(source, errorText)}${transportRecoveryText()}"
        }
    }

    /** 字节源重建次数；重试时没能执行就注明，避免把「没重建」读成「重建了 0 次」。 */
    /** 失败行里的传输现场：连续换传输次数与新传输结果；没换过传输时不写。 */
    private fun transportRecoveryText(): String =
        if (transportSwitches == 0 && transportResult == null) {
            ""
        } else {
            " | 连续换传输: $transportSwitches 次 | 新传输结果: ${transportResult ?: "等待恢复"}"
        }

    private fun byteSourceRebuildText(): String =
        if (loadDiscardSkipped) "$loadByteSourceRebuilds 次（重建未执行）" else "$loadByteSourceRebuilds 次"

    /** 失败来源的日志文案；首次打开、切集与恢复原片共用一套措辞。 */
    private fun failureSourceText(source: LoadFailureSource, errorText: String?): String = when (source) {
        LoadFailureSource.NoFrame ->
            "无帧超时（${NO_FRAME_WINDOW_MILLIS / 1_000} 秒未出帧）"
        LoadFailureSource.NoProgress ->
            "无进展超时（${LOAD_FAIL_DELAY_MILLIS / 1_000} 秒）"
        LoadFailureSource.Core ->
            "播放核心报错（${errorText?.takeIf { it.isNotBlank() } ?: "无错误文本"}）"
    }

    /** 一次加载的开始行：目标、目标索引、来源与当前环境，失败时与事件时间线对照。 */
    private fun logLoadStart(media: MediaFile, index: Int) {
        diagnostics.log {
            "加载开始: ${media.name} | 索引: $index | 来源: ${loadSource.label} | " +
                "播放状态: ${_state.value} | Surface: ${surfaceText()} | 后台: ${backgroundText()}"
        }
    }

    /** 一次加载成功的唯一汇总行：目标名与从开始到出帧的累计运行时长。 */
    private fun logLoadSucceeded() {
        val media = _playlist.value.getOrNull(loadTargetIndex)?.name ?: ""
        diagnostics.log {
            "加载成功: $media | 阶段: ${loadPhaseLabel(loadPhase)} | " +
                "耗时: ${guardElapsed.elapsedMillis()}ms"
        }
    }

    /** 已观察到的事件与各自时刻（都按累计运行时长记）；没有事件时记“无”。 */
    private fun loadEventTimeline(): String {
        val events = ArrayList<String>(7)
        loadRetargets.forEach { events += it }
        loadCompletedAtMillis?.let { events += "加载完成@${it}ms" }
        loadOutputLiveAtMillis?.let { events += "重配@${it}ms" }
        loadRetriedAtMillis?.let { events += "重发@${it}ms" }
        loadFirstFrameAtMillis?.let { events += "首帧@${it}ms" }
        loadPositionAdvancedAtMillis?.let { events += "位置前进@${it}ms" }
        return if (events.isEmpty()) "无" else events.joinToString("、")
    }

    /** 环境字段：是否真会出画面（Surface 可用且视频轨未关闭）与是否在前台各记各的。 */
    private fun surfaceText(): String = if (rendersPicture) "有" else "无"

    private fun backgroundText(): String = if (foreground) "否" else "是"

    /** 阶段日志文案；测试断言文案而不是内部枚举名。 */
    private fun loadPhaseLabel(phase: LoadPhase): String = when (phase) {
        LoadPhase.Pending -> "打开交接"
        LoadPhase.Initial -> "首次加载"
        LoadPhase.Switching -> "切集"
        LoadPhase.Restoring -> "恢复原片"
        LoadPhase.None -> "播放"
    }

    /** 当前加载目标的可读名称；没有名称时回退下标。 */
    private fun loadLabel(): String {
        val name = _playlist.value.getOrNull(loadTargetIndex)?.name
        if (!name.isNullOrBlank()) return name
        return if (loadTargetIndex >= 0) "索引 $loadTargetIndex" else "-"
    }

    /** 缓冲指示延迟出现；加载在延迟内结束就不会闪一下提示。 */
    private fun beginBufferingIndicator() {
        bufferingJob?.cancel()
        _buffering.value = false
        bufferingJob = scope.launch {
            delay(BUFFER_INDICATOR_DELAY_MILLIS)
            if (loadPhase != LoadPhase.None) _buffering.value = true
        }
    }

    /** 就绪信号到达即停掉提示计时；已经显示的提示留到本轮加载结束。 */
    private fun cancelBufferingTimer() {
        bufferingJob?.cancel()
        bufferingJob = null
    }

    private fun endBufferingIndicator() {
        cancelBufferingTimer()
        _buffering.value = false
    }

    /**
     * 会话重置的唯一入口：代际号、切集起点与进度意图只在这里清。
     * 换目标与代际作废共用这份清单；打开交接的开始与撤销要原样恢复旧会话，回退原片要沿用原片的
     * 进度与字幕，各自只改自己那一部分，不走这里。
     */
    private fun resetLoadSession() {
        loadGeneration++
        switchOriginIndex = NO_MEDIA
        restoreAtEndOfEpisode = false
        switchOriginEnded = false
        switchFailureReported = false
        switchFramePending = false
        switchPlaybackStarted = false
        restartFromStartAfterRestore = false
        userSeeked = false
        resumePositionMillis = null
    }

    /** 代际作废：进行中的加载、画面、静音与令牌一起失效；不改变会话本身。 */
    private fun resetLoadState() {
        resetLoadSession()
        generation = null
        syncAudioMute()
        endBufferingIndicator()
        cancelSurfaceRestore()
        cancelLoadGuard()
        endPendingFrameWatchdog()
        _switching.value = false
        _restoring.value = false
        resetSeekForNewLoad()
        settlePresentation()
    }

    /** 开始一轮加载：续播位置未查明前不允许判定就绪，seek 序号从零比较。 */
    private fun beginLoadTracking() {
        loadGeneration++
        generation?.resetReadyForLoad(resumeLookupDone = _resumeMode.value == ResumeMode.FromStart)
        beginReadyTracking()
        userSeeked = false
    }

    /** 新加载作废旧跳转：上一代的预览、落定与执行回报都不再有效。 */
    private fun resetSeekForNewLoad() {
        resetSeekPreviewState()
        clearLandingSeek()
    }

    /** 丢弃整段预览状态：预览位置、末尾下发目标、兜底计时与静音，以及上一代的执行回报。 */
    private fun resetSeekPreviewState() {
        previewEndJob?.cancel()
        previewEndJob = null
        _seekPreviewMillis.value = null
        lastPreviewSeekTargetMillis = null
        lastPreviewSeekId = null
        lastIssuedSeekTargetMillis = null
        lastExecutedSeekId = null
        releasePreviewMute()
    }

    /** 进入一轮加载，并清掉上一轮的新帧等待与切集计时。 */
    private fun beginReadyTracking() {
        // 上一轮记下的那次载体确认属于上一轮加载，不能拿来撤这一轮的黑底。
        carrierFrameAwaitingAspect = false
        carrierFrameAwaitingOutput = false
        switchFramePending = false
        cancelLoadGuard()
        endPendingFrameWatchdog()
        cancelSurfaceRestore()
        settlePresentation()
    }

    /**
     * 按 [ResumeMode] 读记录：读到正的位置就在媒体加载后跳一次。
     * 立即开始查询，避免首帧先到时把就绪判在续播 seek 之前。
     */
    private fun lookUpResumePosition(index: Int, media: MediaFile) {
        if (_resumeMode.value == ResumeMode.FromStart) return
        val lookupSerial = loadGeneration
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val record: MediaProgress? = progressStore.find(media.location)
            if (!active || lookupSerial != loadGeneration) return@launch
            if (loadTargetIndex != index || loadTargetUrl != media.playbackLocation) return@launch
            // 用户已经自己跳转过：查询到的续播位置作废，不能再把画面拉回去。
            resumePositionMillis = if (userSeeked) null else record?.positionMillis?.takeIf { it > 0 }
            generation?.noteResumeLookupDone()
            applyResumePosition()
            val deferred = generation?.takeDeferredReady()
            // 没有续播 seek 时，查询完成前收到的首帧仍然有效；有 seek 时等 seek 后的新信号。
            if (!seekPendingForReady && deferred != null) handleReadySignal(loadPhase, deferred)
            finishLoadWithoutSurface()
        }
    }

    /** 续播 seek 必须在就绪前发出；发出后只认序号不小于它的 ready，之后的 seek 照常接受。 */
    private fun applyResumePosition() {
        if (!resumeLookupDone) return
        // 用户已经自己跳转过：不再补发续播 seek。
        if (userSeeked) {
            resumePositionMillis = null
            return
        }
        val position = resumePositionMillis ?: return
        if (!mediaLoaded) return
        resumePositionMillis = null
        savedPositionMillis = position
        generation?.noteLoadStartPosition(position)
        if (loadPhase != LoadPhase.None) {
            generation?.noteResumeSeek(engine.seekTo(position).serial)
        } else {
            engine.seekTo(position)
        }
    }

    /** 起播字幕：匹配到的外挂一律加载进轨道列表，显示哪一路由 [subtitleStartDecision] 定。 */
    private fun applyStartSubtitles(index: Int) {
        val media = _playlist.value.getOrNull(index) ?: return
        val tracks = engine.embeddedSubtitleTracks()
        val start = subtitleStartDecision(media.name, tracks, directoryEntries)
        start.externalToLoad.forEach { engine.addExternalSubtitle(it.playbackLocation) }
        _subtitleTracks.value = tracks
        _externalSubtitles.value = start.externalToLoad
        applySubtitleSelection(start.selection)
    }

    /** 把选择交给引擎：切到另一路时前一路停显。外挂字幕的身份是条目位置，交给引擎的是它的播放位置。 */
    private fun applySubtitleSelection(selection: SubtitleSelection) {
        when (selection) {
            is SubtitleSelection.Embedded -> engine.selectEmbeddedSubtitle(selection.trackId)
            is SubtitleSelection.External -> engine.selectExternalSubtitle(playbackSubtitleLocation(selection.location))
            SubtitleSelection.Off -> engine.disableSubtitles()
        }
        _subtitleSelection.value = selection
    }

    /** 外挂字幕条目给引擎的位置；菜单里没有这个条目时用位置本身。 */
    private fun playbackSubtitleLocation(location: String): String =
        _externalSubtitles.value.firstOrNull { it.location == location }?.playbackLocation ?: location

    /** 落进度记录；[force] 为假时位置变化不足 [SAVE_INTERVAL_MILLIS] 就不写库。 */
    private fun savePosition(media: MediaFile, force: Boolean = false) {
        if (watchedToEnd || playedPositionMillis == 0L) return
        if (!force && abs(playedPositionMillis - savedPositionMillis) < SAVE_INTERVAL_MILLIS) return
        savedPositionMillis = playedPositionMillis
        val record = MediaProgress(
            location = media.location,
            positionMillis = playedPositionMillis,
            durationMillis = playedDurationMillis,
            lastModified = media.lastModified,
        )
        scope.launch { progressStore.save(record) }
    }

    /**
     * 播放核心重设视口：屏上已有的帧按旧几何渲染，不再算撤黑判据。
     * 只作废撤黑判据，不改黑底与屏上呈现。
     */
    override fun onViewportGeometrySet(loadToken: Int) {
        if (!active) return
        val current = generation ?: return
        if (!current.accepts(loadToken, null)) return
        // 比例晚于帧到达时记下的那次确认属于重设之前那一帧，一并作废。
        carrierFrameAwaitingAspect = false
        carrierFrameAwaitingOutput = false
        _frameDiscards.value += 1
        _viewportGeometrySets.value += 1
    }

    override fun onVideoSizeChanged(width: Int, height: Int, loadToken: Int) {
        if (!active || width <= 0 || height <= 0) return
        // 关闭视频轨只剩音频后，mpv 会重配出一个不属于视频的显示尺寸（实测 960x540），
        // 不能拿它改写比例与方向依据。
        if (!videoTrackEnabled) return
        // 尺寸属于当前代际自己的目标：打开交接与换目标期间旧目标迟到的上报不采纳，
        // 否则会在新目标上屏后拿旧比例重判一次方向。
        val current = generation ?: return
        if (!current.accepts(loadToken, null)) return
        val size = VideoDisplaySize(width, height)
        _videoAspectRatio.value = size.aspectRatio
        diagnostics.log { "视频尺寸: ${width}x${height} 比例=${size.aspectRatio}" }
        // 帧早于比例到达：摆放按这个比例重新派生之后，矩形已提交才采纳，不等下一帧（暂停态没有新帧）。
        // 矩形还没跟上就等载体下一次回报布局，那一次同样不要求出新帧。
        val awaitingCarrierFrame = carrierFrameAwaitingAspect
        settlePresentation()
        if (
            awaitingCarrierFrame &&
            mediaLoaded &&
            (screenFrame == ScreenFrame.None || screenFrame == ScreenFrame.Origin) &&
            carrierRectCommitted() &&
            engine.isViewportApplied()
        ) {
            adoptTargetFrame()
        }
    }

    /** 更新播放状态并记录迁移；相同状态不重复写日志。 */
    private fun updateState(state: PlaybackState) {
        val previous = _state.value
        if (previous == state) return
        _state.value = state
        diagnostics.log { "播放状态: $previous -> $state" }
    }

    /** 加载来源；只用于诊断日志区分打开、手动、列表与片尾。 */
    private enum class LoadTrigger(val label: String) {
        Open("打开"),
        Manual("手动"),
        Playlist("列表"),
        EndOfEpisode("片尾"),
    }

    /** 加载的“进展”证据；任一条在首次出现时结束本轮看护。 */
    private enum class LoadProgress { FirstFrame, PositionAdvanced }

    /** 把 mpv 线程的回调按顺序投递到控制层所在的线程。 */
    private class MarshallingListener(
        private val target: PlaybackEngine.Listener,
        private val scope: CoroutineScope,
    ) : PlaybackEngine.Listener {
        override fun onMediaLoaded(targetUrl: String?, loadToken: Int, hasVideo: Boolean) {
            scope.launch { target.onMediaLoaded(targetUrl, loadToken, hasVideo) }
        }

        override fun onFirstFrameReady(
            needsFrameConfirmation: Boolean,
            targetUrl: String?,
            seekSerial: Int,
            loadToken: Int,
        ) {
            scope.launch {
                target.onFirstFrameReady(needsFrameConfirmation, targetUrl, seekSerial, loadToken)
            }
        }

        override fun onSeekExecuted(seekId: Long, targetMillis: Long) {
            scope.launch { target.onSeekExecuted(seekId, targetMillis) }
        }

        override fun onLoadActivity(activity: LoadActivity, loadToken: Int?) {
            scope.launch { target.onLoadActivity(activity, loadToken) }
        }

        override fun onFramePresented(loadToken: Int) {
            scope.launch { target.onFramePresented(loadToken) }
        }

        override fun onPauseChanged(paused: Boolean) {
            scope.launch { target.onPauseChanged(paused) }
        }

        override fun onPlaybackEnded(loadToken: Int) {
            scope.launch { target.onPlaybackEnded(loadToken) }
        }

        override fun onPlaybackFailed(loadToken: Int, errorText: String?) {
            scope.launch { target.onPlaybackFailed(loadToken, errorText) }
        }

        override fun onPositionChanged(positionMillis: Long, durationMillis: Long) {
            scope.launch { target.onPositionChanged(positionMillis, durationMillis) }
        }

        override fun onViewportGeometrySet(loadToken: Int) {
            scope.launch { target.onViewportGeometrySet(loadToken) }
        }

        override fun onVideoSizeChanged(width: Int, height: Int, loadToken: Int) {
            scope.launch { target.onVideoSizeChanged(width, height, loadToken) }
        }
    }

    companion object {
        /** 起播与切换文件后的音频淡入时长，固定值；seek 不做淡入。 */
        const val FADE_IN_MILLIS = 500L

        /**
         * 拖动预览重发 seek 的目标差阈值：目标与最后一次下发相差超过这段时长就补一跳。
         * 取 300 毫秒是为了让松手落点与手指位置最多差这么多，从而不需要在松手后补发。
         */
        const val PREVIEW_SEEK_DEAD_ZONE_MILLIS = 300L

        /**
         * 预览与落定目标离片尾留出的安全余量。必须严格大于「播完」容差：
         * 播完判据是「位置 ≥ 时长 − 容差」，余量取同比只会把目标夹在播完带内。
         */
        const val PREVIEW_END_MARGIN_MILLIS = 2_000L

        /** 落定通知的进程级序号：跨控制器实例也单调，界面据此只撤掉比它旧的保持值。 */
        internal val settlementIds = AtomicLong(0L)

        /** 拖动预览的心跳周期；界面在拖动期间按此周期通知控制层。 */
        const val PREVIEW_HEARTBEAT_MILLIS = 1_000L

        /** 拖动预览的兜底窗口：心跳停这么久才收尾，容忍两次心跳丢失。 */
        const val PREVIEW_IDLE_TIMEOUT_MILLIS = 3_000L

        /** 缓冲指示的延迟：超过这个时长仍未就绪才显示提示。 */
        const val BUFFER_INDICATOR_DELAY_MILLIS = 1000L

        /** 挂载后等播放核心首个新帧的时长；仍无新帧只翻转一次视频输出。 */
        const val SURFACE_RESTORE_WAIT_MILLIS = 3_000L

        /** 切集结束、状态已就绪却还没上屏时，等新帧的总窗口。 */
        const val NO_FRAME_WINDOW_MILLIS = 60_000L

        /** 加载从最近一次目标开始算的判失败时长；重发不顺延，三个阶段共用。 */
        const val LOAD_FAIL_DELAY_MILLIS = 10_000L

        /** 同一目标连续最多换传输次数；真实进展清零。 */
        const val MAX_TRANSPORT_SWITCHES = 2

        private const val NO_MEDIA = -1

        /** 引擎的位置回调比落库所需的频率高得多。 */
        private const val SAVE_INTERVAL_MILLIS = 5_000L

        /** 位置与时长的差在这个范围内就算播到了结尾。 */
        private const val END_TOLERANCE_MILLIS = 1_000L

        /** 定时暂停的分钟换算。 */
        private const val MINUTE_MILLIS = 60_000L
    }
}

/**
 * 区分控制器自身 resume 产生的加载事件回声与真实加载活动。
 * resume 的回声只表现为同一加载令牌的 PLAYBACK_RESTART，最多忽略 [MAX_RESUME_ECHOES] 次；
 * 只有同一令牌的 START_FILE/FILE_LOADED/SEEK/END_FILE 才结束回声期，
 * 旧代际事件不会提前解除，之后的 PLAYBACK_RESTART 重新按真实事件处理。
 */
internal class ResumeActivityGate {

    private var resumeToken: Int? = null
    private var remainingEchoes = 0

    /** 控制器下发 resume 时绑定本次加载令牌，并重置回声次数上限。 */
    fun onResume(loadToken: Int) {
        resumeToken = loadToken
        remainingEchoes = MAX_RESUME_ECHOES
    }

    /** 返回 true 表示该事件是自身 resume 的回声，应忽略；真实活动返回 false。 */
    fun shouldIgnore(activity: LoadActivity, loadToken: Int?): Boolean {
        val sameLoad = loadToken != null && loadToken == resumeToken
        if (activity == LoadActivity.PlaybackRestart) {
            if (!sameLoad || remainingEchoes <= 0) return false
            remainingEchoes--
            return true
        }
        // 只有同一加载的真实事件才结束回声期；旧代际事件不能提前解除。
        if (sameLoad && (activity == LoadActivity.StartFile || activity == LoadActivity.FileLoaded ||
                activity == LoadActivity.Seek || activity == LoadActivity.EndFile)
        ) {
            resumeToken = null
            remainingEchoes = 0
        }
        return false
    }

    /** 切集收尾时清除回声期，避免影响下一次加载。 */
    fun reset() {
        resumeToken = null
        remainingEchoes = 0
    }

    private companion object {
        /** 一次 resume 最多吞掉的回声事件数；超出后按真实事件刷新窗口。 */
        const val MAX_RESUME_ECHOES = 3
    }
}

/**
 * 累计运行时长：只在运行期间累积，挂起时把已跑的一段结算进累计值。
 * 所有等待窗口都读它判定，不用墙上时钟重算剩余，挂起期间流逝的时间不进入任何判据。
 */
internal class RunningDuration(private val nowMillis: () -> Long) {

    private var accumulatedMillis = 0L
    private var runningSinceMillis: Long? = null

    /** 当前累计的运行时长；挂起期间不再增长。 */
    fun elapsedMillis(): Long {
        val since = runningSinceMillis ?: return accumulatedMillis
        return accumulatedMillis + (nowMillis() - since).coerceAtLeast(0L)
    }

    /** 开始或继续累积；已经在运行时不变。 */
    fun start() {
        if (runningSinceMillis == null) runningSinceMillis = nowMillis()
    }

    /** 挂起累积：把运行中的这一段结算进累计值。 */
    fun suspend() {
        val since = runningSinceMillis ?: return
        accumulatedMillis += (nowMillis() - since).coerceAtLeast(0L)
        runningSinceMillis = null
    }

    /** 清零并挂起；重新计时由调用方按计时条件再 [start]。 */
    fun reset() {
        accumulatedMillis = 0L
        runningSinceMillis = null
    }
}

/** 落定 seek 的通知：一次落定一个 [id]，界面只撤掉比它旧的进度保持值。 */
data class SeekSettlement(val id: Long, val targetMillis: Long)
