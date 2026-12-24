package com.cc3301.ccplayer.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 拖动预览与落定：预览目标、seek 身份、落定等待、静音与暂停回声、兜底计时与滚轮基数的唯一持有者。
 *
 * interface 只收用户意图与引擎事实；预览与会话闸门由调用方（PlaybackController）判断后转发，
 * 引擎下发与播放状态迁移经注入的出口完成。
 *
 * 外部跳转沿用同一条收尾路径：落点取最后一次已下发的目标；给定目标时照常下发一次普通 seek，
 * 与已下发目标相同时复用那一跳的 seekId。
 */
internal class SeekPreviewSession(
    private val scope: CoroutineScope,
    /** 下发预览 seek，返回这一跳的 seekId。 */
    private val issuePreviewSeek: (Long) -> Long,
    /** 下发普通 seek，返回这一跳的 seekId。 */
    private val issueSeek: (Long) -> Long,
    /** 吞掉的暂停回声收场后、仍应播放时恢复引擎；是否仍应播放由调用方判断。 */
    private val resumeAfterPauseEcho: () -> Unit,
    /** 预览静音变化：调用方据此同步音频静音。 */
    private val onPreviewMuteChanged: () -> Unit = {},
    /** 落定开始前：用户主动跳转后的收尾（清片尾黑底、撤销停在片尾）。 */
    private val onBeforeLanding: () -> Unit = {},
    /** 加载期的外部跳转改写这一代的起播位置。 */
    private val onLoadStartPosition: (Long) -> Unit = {},
    /** 落定进度先停在目标上。 */
    private val onProgressLanded: (Long) -> Unit = {},
) {
    private val _seekPreviewMillis = MutableStateFlow<Long?>(null)
    val seekPreviewMillis: StateFlow<Long?> = _seekPreviewMillis.asStateFlow()

    private val _seekSettlement = MutableStateFlow<SeekSettlement?>(null)
    val seekSettlement: StateFlow<SeekSettlement?> = _seekSettlement.asStateFlow()

    /** 预览 seek 期间音频已静音；进入预览时置位，恢复只走 [releasePreviewMute]。 */
    var previewMuted: Boolean = false
        private set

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

    /** 预览的兜底收尾计时；预览结束时取消。 */
    private var previewEndJob: Job? = null

    /** 拖动中的一次预览更新：写下手指位置，[requestSeek] 决定是否下发预览 seek。 */
    fun updatePreview(positionMillis: Long, requestSeek: Boolean, durationMillis: Long) {
        enterPreview(positionMillis, requestSeek, durationMillis)
        // 拖动期间靠 [heartbeat] 续命：按住不动不是手感事件，不能当作预览结束。
        if (previewEndJob == null) schedulePreviewEnd()
    }

    /** 拖动期间的心跳：只要还在拖，兜底就不收尾。 */
    fun heartbeat() {
        if (_seekPreviewMillis.value == null) return
        schedulePreviewEnd()
    }

    /**
     * 滚轮一档：以最后一次已下发的 seek 目标为基数累计 [deltaMillis]，返回新的预览目标。
     * 基数不看播放位置有没有跟上，播放核心还在上一跳时就接着那个落点继续走，连滚按格累加。
     * 一格就是一次完整的跳转：下发后当场收尾并解除静音，不设等待窗口。
     */
    fun wheelStep(deltaMillis: Long, positionMillis: Long, durationMillis: Long): Long? {
        if (durationMillis <= 0L) return null
        val baseMillis = lastIssuedSeekTargetMillis ?: positionMillis
        val target = (baseMillis + deltaMillis).coerceIn(0L, durationMillis)
        if (target == baseMillis) return null
        enterPreview(target, requestSeek = true, durationMillis = durationMillis)
        endPreview(commit = true, landingAllowed = true)
        return target
    }

    /** 松手或取消拖动：落点取最后一次已下发的目标，声音当场恢复；没有预览时不动作。 */
    fun commitPreview(landingAllowed: Boolean) {
        endPreview(commit = true, landingAllowed = landingAllowed)
    }

    /**
     * 外部立即跳转：与松手收尾同一条路径，声音当场恢复，seek 不做淡入。
     * [loading] 为真表示这次跳转发生在加载期，需要把落点改写为这一代的起播位置。
     */
    fun seekTo(positionMillis: Long, loading: Boolean) {
        endPreview(
            commit = true,
            landingAllowed = true,
            commitTarget = positionMillis,
            external = true,
            loading = loading,
        )
    }

    /** 取消预览：落定作废，声音当场恢复。切集、停止、换目标与会话结束都走这里。 */
    fun cancelPreview() {
        endPreview(commit = false, landingAllowed = false)
    }

    /** 新加载作废旧跳转：上一代的预览、落定、兜底计时与执行回报都不再有效。 */
    fun resetForNewLoad() {
        previewEndJob?.cancel()
        previewEndJob = null
        _seekPreviewMillis.value = null
        lastPreviewSeekTargetMillis = null
        lastPreviewSeekId = null
        lastIssuedSeekTargetMillis = null
        lastExecutedSeekId = null
        releasePreviewMute()
        pendingLanding = null
    }

    /**
     * 播放核心回报一条 seek 已执行：只有本代自己下发的那一跳才算数。
     * 旧代或已被覆盖的旧跳的回执直接丢弃，既不结算，也不改写本代的执行身份。
     */
    fun onSeekExecuted(seekId: Long) {
        if (seekId != pendingLanding?.seekId && seekId != lastPreviewSeekId) return
        lastExecutedSeekId = seekId
        if (pendingLanding?.seekId != seekId) return
        settleLanding()
    }

    /** 播放位置样本：追上滚轮落点后，下一格改以播放位置为基数。 */
    fun onPositionChanged(positionMillis: Long) {
        if (lastIssuedSeekTargetMillis?.let { abs(positionMillis - it) <= PREVIEW_SEEK_DEAD_ZONE_MILLIS } == true) {
            lastIssuedSeekTargetMillis = null
        }
    }

    /**
     * 引擎暂停回声：预览或预览落定期间吞掉并记下，返回 true 表示调用方不改写播放意图。
     */
    fun onPauseEcho(): Boolean {
        if (!isPreviewLandingInFlight) return false
        ignoredPauseEcho = true
        return true
    }

    /** 播放核心报错结束会话：恢复预览静音并收掉吞掉的暂停回声。 */
    fun onPlaybackFailed() {
        releasePreviewMute()
        settlePauseEcho()
    }

    /**
     * 吞掉的 keep-open 暂停回声在这里收场：清标志；
     * 仍为播放态且没有新加载接管引擎时经出口恢复播放。
     */
    private fun settlePauseEcho() {
        if (!ignoredPauseEcho) return
        ignoredPauseEcho = false
        resumeAfterPauseEcho()
    }

    /** 恢复预览静音：落定执行完、预览被取消或会话结束时都只能经由这里恢复。 */
    private fun releasePreviewMute() {
        if (!previewMuted) return
        previewMuted = false
        onPreviewMuteChanged()
    }

    /** 预览中，或落定还没执行完：位置样本不让进度跟随。 */
    val isPositionSuppressed: Boolean
        get() = _seekPreviewMillis.value != null || pendingLanding != null

    /** 预览中，或预览来源的落定还没执行完：播完判定与引擎暂停回声都要让路。 */
    val isPreviewLandingInFlight: Boolean
        get() = _seekPreviewMillis.value != null || pendingLanding?.fromPreview == true

    /** 预览的唯一写入入口。 */
    private fun enterPreview(positionMillis: Long, requestSeek: Boolean, durationMillis: Long) {
        // 新的拖动接管进度显示：上一次落定的等待作废，旧目标不再回写界面。
        pendingLanding = null
        val target = positionMillis.coerceAtLeast(0)
        // 预览目标恒为手指真实位置：死区只拦下发，不参与目标本身。
        _seekPreviewMillis.value = target
        if (requestSeek) issuePreviewSeekFor(target, durationMillis)
    }

    /** 下发一次预览 seek；是否重发由界面按像素死区判定，仍在执行的那一跳被改写后重新下发，队列只留最后目标。 */
    private fun issuePreviewSeekFor(target: Long, durationMillis: Long) {
        val clamped = previewSeekTarget(target, durationMillis)
        acquirePreviewMute()
        lastPreviewSeekTargetMillis = clamped
        lastPreviewSeekId = issuePreviewSeek(clamped)
    }

    /**
     * 预览下发与落定的目标都离片尾留出安全余量：落进这条带里的 seek 会把文件推到片尾，
     * 触发 eof-reached 的播完判定。余量严格大于「播完」容差，夹取结果才在播完带外。
     * 时长本身不超过余量时，余量按半程缩，保证预览仍有可拖动的区间；
     * 这种短片里任何位置都可能落在播完带内，由预览守卫兜底。
     */
    private fun previewSeekTarget(positionMillis: Long, durationMillis: Long): Long {
        if (durationMillis <= 0L) return positionMillis
        val margin = minOf(PREVIEW_END_MARGIN_MILLIS, durationMillis / 2)
        val limit = (durationMillis - margin).coerceAtLeast(0L)
        return positionMillis.coerceIn(0L, limit)
    }

    /** 兜底：预览活跃但 [PREVIEW_IDLE_TIMEOUT_MILLIS] 内没有心跳时自动收尾。 */
    private fun schedulePreviewEnd() {
        previewEndJob?.cancel()
        previewEndJob = scope.launch {
            delay(PREVIEW_IDLE_TIMEOUT_MILLIS)
            // 兜底收尾只清状态与声音，不落定、不改写与预览无关的播放状态。
            endPreview(commit = false, landingAllowed = false)
        }
    }

    /**
     * 预览的唯一结束入口：收起预览位置与兜底计时，并当场恢复声音。
     * [commit] 为真且 [landingAllowed] 为真时落定画面：落点取最后一次已下发的目标，一律不补发；
     * [commitTarget] 为外部跳转的目标，照常下发一次普通 seek（同目标复用已下发那一跳）。
     * [external] 为真表示外部跳转：不受加载期闸门约束。
     */
    private fun endPreview(
        commit: Boolean,
        landingAllowed: Boolean,
        commitTarget: Long? = null,
        external: Boolean = false,
        loading: Boolean = false,
    ) {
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
            settlePauseEcho()
            pendingLanding = null
            return
        }
        // 会话已结束或预览落定的加载期闸门挡住了这次落定：没有落定可等，吞掉的暂停回声在这里收场。
        if (!landingAllowed) {
            settlePauseEcho()
            return
        }
        val target: Long
        val seekId: Long
        if (commitTarget != null) {
            target = commitTarget
            // 外部跳转与已下发目标完全相同时复用那一跳：同一目标再下发一次会让画面先闪一下。
            seekId = issued?.takeIf { it.first == target }?.second ?: issueSeek(target)
        } else {
            // 松手一律不补发：没有已下发目标就没有落点，只收尾，不改写与预览无关的播放状态。
            val landing = issued ?: run {
                settlePauseEcho()
                return
            }
            target = landing.first
            seekId = landing.second
        }
        onBeforeLanding()
        // 外部跳转改写这一代加载的落点：就绪时进度从它开始，不回到加载起点。
        if (external && loading) onLoadStartPosition(target)
        landPreview(target, seekId, fromPreview = commitTarget == null)
    }

    /**
     * 登记落定：进度先停在目标上，等播放核心回报这一跳已执行后再放开。
     * 复用的那一跳此前已经回报过执行时，落定当场结算。
     */
    private fun landPreview(targetMillis: Long, seekId: Long, fromPreview: Boolean) {
        lastIssuedSeekTargetMillis = targetMillis
        onProgressLanded(targetMillis)
        pendingLanding = LandingSeek(seekId, targetMillis, fromPreview)
        if (lastExecutedSeekId == seekId) settleLanding()
    }

    /** 落定结算：只决定画面；声音已在收尾时恢复，seek 不做淡入，再按进程级序号通知界面撤掉保持值。 */
    private fun settleLanding() {
        val landing = pendingLanding ?: return
        pendingLanding = null
        // 预览期间吞掉的暂停回声在这里收尾：原本在播放就让引擎接着播。
        settlePauseEcho()
        _seekSettlement.value = SeekSettlement(settlementIds.incrementAndGet(), landing.targetMillis)
    }

    /** 预览静音：整段拖动只静音一次，逐次 seek 各自淡入会造成断续爆音。 */
    private fun acquirePreviewMute() {
        if (previewMuted) return
        previewMuted = true
        onPreviewMuteChanged()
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

    companion object {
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
    }
}

/** 落定 seek 的通知：一次落定一个 [id]，界面只撤掉比它旧的进度保持值。 */
data class SeekSettlement(val id: Long, val targetMillis: Long)
