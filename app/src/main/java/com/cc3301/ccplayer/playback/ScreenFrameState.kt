package com.cc3301.ccplayer.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 打开交接可撤销的画面帧状态：撤销时把屏上画面、黑底与交接前比例放回交接前。 */
internal data class ScreenFrameHandover(
    val screenFrame: ScreenFrame,
    val originAspectRatio: Double?,
    val holdBlack: Boolean,
    val quietBlack: Boolean,
    val aspectRatioBeforeHandover: Double?,
)

/**
 * 画面帧状态 module：屏上停着哪一帧、铺不铺黑与画面几何的唯一持有者。
 *
 * 事件进、摆放结论出：加载代际只发画面迁移意图，画面载体只报帧与布局，界面只读
 * [picturePlacement]、[targetHasVideo]、[quietBlack] 等结论。[picturePlacement] 的黑底闸与
 * 摆放结论仍由 [deriveSurfacePresentation] 与 [PicturePlacement] 产出，本类不另算判据。
 */
internal class ScreenFrameState {

    /** 画面摆放结论：屏幕上该显示什么、视图矩形与是否铺黑都只在这里产出，界面只读。 */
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

    /** 屏上停着的是哪一帧；撤旧帧与比例切换都只认它。 */
    var screenFrame: ScreenFrame = ScreenFrame.None
        private set

    /** 切集起点沿用的旧画面比例；没有沿用旧画面时为空。 */
    var originAspectRatio: Double? = null
        private set

    /** 片尾恢复就绪后保持黑底，直到播放/暂停、seek、新加载或 stop。 */
    var holdBlack: Boolean = false
        private set

    /**
     * 本次加载的目标是否已确认会出画面（收到过重配、首帧信号或引擎回报的出帧）。
     * 载体在它成立之前回报的帧不算归属本次加载：上一条视频残留的缓冲可能在那时上屏。
     * 切集阶段早到的帧先记下，确认成立时再按暂停态判一次。
     */
    var outputLive: Boolean = false
        private set

    /** 目标首次接管视频输出的时刻；用来区分「解不出帧」与「帧出了没上屏」。 */
    var outputLiveAtMillis: Long? = null
        private set

    /** 黑屏期间不显示缓冲提示的请求值；[settle] 后只有确实没有画面时才发布。 */
    private var quietBlackRequested = false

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

    /** 首次打开：没有可沿用的旧目标，屏上从黑屏开始。 */
    fun beginFirst() {
        resetForNewTarget(quietBlack = false)
    }

    /** 打开新目标：撤掉旧画面铺黑，黑屏期间不显示缓冲提示。 */
    fun beginOpen() {
        resetForNewTarget(quietBlack = true)
    }

    private fun resetForNewTarget(quietBlack: Boolean) {
        screenFrame = ScreenFrame.None
        originAspectRatio = null
        holdBlack = false
        outputLive = false
        quietBlackRequested = quietBlack
    }

    /**
     * 切集：前台且屏上有画面时沿用旧画面（[ScreenFrame.Origin]），目标画面接管前都按旧比例摆放；
     * 否则铺黑等新帧。
     */
    fun beginSwitch(inheritOrigin: Boolean, originAspectRatio: Double?, quietBlack: Boolean = true) {
        screenFrame = if (inheritOrigin) ScreenFrame.Origin else ScreenFrame.None
        this.originAspectRatio = originAspectRatio
        holdBlack = false
        quietBlackRequested = quietBlack
        outputLive = false
    }

    /** 改目标：沿用当前画面，只把目标输出确认作废。 */
    fun retarget() {
        outputLive = false
    }

    /**
     * 恢复原片：屏上画面取传入值，[holdBlack] 为真时按黑底等原片重新出帧。
     * 恢复一律以暂停开始，出声由引擎状态决定。
     */
    fun beginRestore(screenFrame: ScreenFrame, originAspectRatio: Double?, holdBlack: Boolean) {
        this.screenFrame = screenFrame
        this.originAspectRatio = originAspectRatio
        this.holdBlack = holdBlack
        quietBlackRequested = false
        outputLive = false
    }

    /** 新一轮加载的看护开始：上一轮的目标接管时刻作废。 */
    fun resetOutputLiveAtMillis() {
        outputLiveAtMillis = null
    }

    /** 目标已确认会出画面：记下时刻，载体在此之后回报的帧才算归属本次加载。 */
    fun noteOutputLive(atMillis: Long) {
        outputLive = true
        if (outputLiveAtMillis == null) outputLiveAtMillis = atMillis
    }

    /**
     * 进入新一轮加载：上一轮的目标输出确认作废；屏上停着目标画面时撤成黑底。
     * 上一轮记下的载体确认由调用方在开始新等待时清掉。
     */
    fun resetForNewLoad() {
        outputLive = false
        if (screenFrame == ScreenFrame.Target) screenFrame = ScreenFrame.None
    }

    /** 目标帧上屏：屏上换成当前加载的画面，黑屏提示解除。 */
    fun showTargetFrame() {
        screenFrame = ScreenFrame.Target
        quietBlackRequested = false
    }

    /** 撤掉屏上的帧；这次黑屏是否显示提示保持不变。 */
    fun dropFrame() {
        screenFrame = ScreenFrame.None
        originAspectRatio = null
    }

    /** 撤掉屏上的帧，并让这次黑屏不显示缓冲提示。 */
    fun dropFrameQuietly() {
        dropFrame()
        quietBlackRequested = true
    }

    /** 接管信号到了却等不到帧：撤掉屏上的帧，按黑底等原片重新出帧。 */
    fun abandonFrame() {
        screenFrame = ScreenFrame.None
        originAspectRatio = null
        holdBlack = true
    }

    /** 片尾黑底：用户操作或新加载时解除。 */
    fun setHoldBlack(hold: Boolean) {
        holdBlack = hold
    }

    /** 黑屏期间是否显示缓冲提示。 */
    fun setQuietBlack(quiet: Boolean) {
        quietBlackRequested = quiet
    }

    /**
     * 进入打开交接：撤旧帧、铺黑、保持静默黑屏；旧目标已就绪时留下可撤销的画面快照
     * （[capture] 为真），旧目标还在加载时没有可恢复的画面事实。
     */
    fun beginHandover(capture: Boolean, currentAspectRatio: Double?): ScreenFrameHandover? {
        val snapshot = if (capture) {
            ScreenFrameHandover(
                screenFrame = screenFrame,
                originAspectRatio = originAspectRatio,
                holdBlack = holdBlack,
                quietBlack = quietBlackRequested,
                aspectRatioBeforeHandover = currentAspectRatio,
            )
        } else {
            null
        }
        screenFrame = ScreenFrame.None
        originAspectRatio = null
        holdBlack = false
        quietBlackRequested = true
        outputLive = false
        return snapshot
    }

    /** 撤销打开交接：把快照里的画面事实放回，返回交接前那个目标的比例。 */
    fun restoreHandover(snapshot: ScreenFrameHandover): Double? {
        screenFrame = snapshot.screenFrame
        originAspectRatio = snapshot.originAspectRatio
        holdBlack = snapshot.holdBlack
        quietBlackRequested = snapshot.quietBlack
        return snapshot.aspectRatioBeforeHandover
    }

    /** 代际作废后没有可沿用的画面帧事实：回到首次打开前的默认值，随后由 [settle] 收进摆放结论。 */
    fun clear() {
        screenFrame = ScreenFrame.None
        originAspectRatio = null
        holdBlack = false
        quietBlackRequested = false
        outputLive = false
        outputLiveAtMillis = null
    }

    /**
     * 界面喂入画面摆放的输入事实：视频区容器尺寸（像素）与是否还在等屏幕方向。
     * 容器尺寸变化当场提交几何；事实没变不重排提交。
     */
    fun onPlacementFacts(containerWidth: Int, containerHeight: Int, orientationPending: Boolean) {
        val current = _picturePlacement.value
        val geometry = if (containerWidth > 0 && containerHeight > 0) {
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
     * 画面载体回报「画面已就位」：记下布局宽高，返回这一帧是否可以采纳。
     * 屏上还没有画面时，撤黑只认这一条，且只认归属本次加载的帧：本次加载确认会出画面之前到达的帧
     * 当场不采纳；切集期间先记下，暂停态确认到达时再判一次。比例未知、矩形未提交或窗口几何未生效
     * 都不采纳。
     */
    fun onCarrierFramePresented(
        laidOutWidth: Int,
        laidOutHeight: Int,
        active: Boolean,
        mediaLoaded: Boolean,
        switching: Boolean,
        targetAspectRatio: Double?,
        viewportApplied: Boolean,
    ): Boolean {
        carrierLaidOutSize = VideoDisplaySize(laidOutWidth, laidOutHeight)
        if (!active || !mediaLoaded) return false
        if (screenFrame != ScreenFrame.None && screenFrame != ScreenFrame.Origin) return false
        if (!outputLive) {
            carrierFrameAwaitingOutput = switching
            return false
        }
        return judgeCarrierFrame(targetAspectRatio, viewportApplied)
    }

    /**
     * 本次加载确认会出画面：暂停态切集没有后续帧，确认之前到达的那一帧现在按本次加载的帧重新判一次。
     */
    fun settleCarrierFrameAwaitingOutput(
        paused: Boolean,
        mediaLoaded: Boolean,
        targetAspectRatio: Double?,
        viewportApplied: Boolean,
    ): Boolean {
        if (!carrierFrameAwaitingOutput) return false
        carrierFrameAwaitingOutput = false
        if (!paused || !mediaLoaded) return false
        if (screenFrame != ScreenFrame.None && screenFrame != ScreenFrame.Origin) return false
        return judgeCarrierFrame(targetAspectRatio, viewportApplied)
    }

    /** 载体这一帧能不能采纳：比例已知、视图矩形已提交、窗口几何已生效，三条都成立。 */
    private fun judgeCarrierFrame(targetAspectRatio: Double?, viewportApplied: Boolean): Boolean {
        if (!hasKnownVideoAspectRatio(targetAspectRatio)) {
            carrierFrameAwaitingAspect = true
            return false
        }
        if (!carrierRectCommitted()) return false
        if (!viewportApplied) return false
        return true
    }

    /** 视图矩形是否已按摆放结论提交：布局宽高取画面载体最近一次回报，没回报过不算提交。 */
    private fun carrierRectCommitted(): Boolean {
        val laidOut = carrierLaidOutSize ?: return false
        return pictureViewportCommitted(_picturePlacement.value.viewport, laidOut.width, laidOut.height)
    }

    /**
     * 比例到达或变化：按新比例重新摆放；帧早于比例到达时，矩形已提交就直接采纳，不等下一帧。
     * 返回 true 表示那一帧现在可以采纳。
     */
    fun onTargetAspectRatioChanged(
        targetAspectRatio: Double?,
        targetHasVideo: Boolean,
        mediaLoaded: Boolean,
        viewportApplied: Boolean,
    ): Boolean {
        val awaitingCarrierFrame = carrierFrameAwaitingAspect
        settle(targetAspectRatio, targetHasVideo)
        return awaitingCarrierFrame &&
            mediaLoaded &&
            (screenFrame == ScreenFrame.None || screenFrame == ScreenFrame.Origin) &&
            carrierRectCommitted() &&
            viewportApplied
    }

    /**
     * 播放核心重设视口：屏上已有的帧按旧几何渲染，不再算撤黑判据。
     * 只作废撤黑判据与之前记下的载体确认，不改黑底与屏上呈现。
     */
    fun onViewportGeometrySet() {
        carrierFrameAwaitingAspect = false
        carrierFrameAwaitingOutput = false
        _frameDiscards.value += 1
        _viewportGeometrySets.value += 1
    }

    /** 新的一轮加载：上一轮记下的载体确认不属于这一轮。 */
    fun clearCarrierFrameAwaiting() {
        carrierFrameAwaitingAspect = false
        carrierFrameAwaitingOutput = false
    }

    /** 采纳目标帧：清掉等待中的载体确认，屏上换成目标画面并重新派生摆放。 */
    fun adoptTargetFrame(targetAspectRatio: Double?, targetHasVideo: Boolean) {
        clearCarrierFrameAwaiting()
        showTargetFrame()
        settle(targetAspectRatio, targetHasVideo)
    }

    /** 唯一的派生点：把当前画面事实交给 [deriveSurfacePresentation]，再收进画面摆放结论并发布。 */
    fun settle(targetAspectRatio: Double?, targetHasVideo: Boolean) {
        val presentation = deriveSurfacePresentation(
            screenFrame = screenFrame,
            targetHasVideo = targetHasVideo,
            holdBlack = holdBlack,
            originAspectRatio = originAspectRatio,
            targetAspectRatio = targetAspectRatio,
            quietBlack = quietBlackRequested,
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
}
