package com.cc3301.ccplayer.library

/** 条目上次抽帧的结果。 */
internal sealed interface PreviewEntryResult {
    /** 出了图。 */
    data object Image : PreviewEntryResult

    /** 解码成功但没有可用图；[expiresAtMillis] 之后重新按可能有图处理。 */
    data class NoImage(val expiresAtMillis: Long) : PreviewEntryResult

    /** 抽取失败；[stage] 是失败落在的那一环。 */
    data class Failed(val stage: PreviewFailureStage) : PreviewEntryResult
}

/**
 * 抽帧状态：一个条目在本次运行内的抽帧状况——上次结果、已试次数、最早可再试时刻、是否对预取抑制。
 * 由抽帧源持有，抽帧源与可见请求调度器读同一份；只描述结果，不含进行中的任务。
 */
class PreviewEntryState internal constructor() {

    /** 已试次数：连续失败累计；出图、确认无图或开始新一轮可见订阅后清零，本地与网络同一规则。 */
    @Volatile
    var attempts: Int = 0
        private set

    /** 上次结果；还没有结果时为 null。无图记忆的有效期也在这份结果里，过期不丢记录。 */
    @Volatile
    internal var result: PreviewEntryResult? = null
        private set

    /** 最早可再试时刻（单调毫秒）；0 表示没有退避。 */
    @Volatile
    internal var retryAtMillis: Long = 0
        private set

    /** 预取抑制：预取失败或无图后不再重复预取，变为可见时清除。 */
    @Volatile
    internal var prefetchSuppressed: Boolean = false
        private set

    /** 时长补读连续失败次数；退避按它成倍增长。 */
    @Volatile
    internal var durationAttempts: Int = 0
        private set

    /** 开始新一轮可见订阅：已试次数从零计，上次结果保留。 */
    @Synchronized
    internal fun resetAttempts() {
        attempts = 0
    }

    /** 记一次抽取失败；返回累计失败次数。 */
    @Synchronized
    internal fun fail(stage: PreviewFailureStage): Int {
        attempts++
        result = PreviewEntryResult.Failed(stage)
        return attempts
    }

    /** 给出图结果：失败计数、上次结果与预取抑制一起清掉。 */
    @Synchronized
    internal fun succeed() {
        attempts = 0
        result = PreviewEntryResult.Image
        prefetchSuppressed = false
    }

    /** 记「确认无图」：失败计数清零，到期后重新按可能有图处理。 */
    @Synchronized
    internal fun recordNoImage(expiresAtMillis: Long) {
        attempts = 0
        result = PreviewEntryResult.NoImage(expiresAtMillis)
    }

    /** 只清「确认无图」，其余字段不动。 */
    @Synchronized
    internal fun forgetNoImage() {
        if (result !is PreviewEntryResult.NoImage) return
        result = null
    }

    /** 「确认无图」是否仍在有效期内；其余结果一律为否。 */
    internal fun isNoImageFresh(nowMillis: Long): Boolean =
        (result as? PreviewEntryResult.NoImage)?.let { nowMillis < it.expiresAtMillis } == true

    @Synchronized
    internal fun suppressPrefetch() {
        prefetchSuppressed = true
    }

    @Synchronized
    internal fun clearPrefetchSuppression() {
        prefetchSuppressed = false
    }

    /** 记一次时长补读失败；返回连续失败次数。 */
    @Synchronized
    internal fun failDuration(): Int {
        durationAttempts++
        return durationAttempts
    }

    /** 推迟到 [millis] 才允许重试。 */
    @Synchronized
    internal fun deferUntil(millis: Long) {
        retryAtMillis = millis
    }

    /** 时长补读恢复正常：失败计数与退避一起清掉。 */
    @Synchronized
    internal fun clearDurationFailure() {
        durationAttempts = 0
        retryAtMillis = 0
    }

    companion object {
        /** 「确认无图」的进程内记忆有效期：10 分钟。 */
        const val NO_IMAGE_TTL_MILLIS = 10 * 60 * 1000L
    }
}

/** 条目状态表的一次查询结果：未碰、已淘汰与有记录各有取值，不共用一个空值。 */
sealed interface PreviewEntryLookup {

    /** 本次运行还没碰过这一条。 */
    data object Untouched : PreviewEntryLookup

    /** 记录按容量淘汰掉了，但这一条本次运行碰过。 */
    data object Evicted : PreviewEntryLookup

    /** 有记录；上次结果、已试次数与退避都在 [state] 里。 */
    data class Recorded(val state: PreviewEntryState) : PreviewEntryLookup
}

/** 有记录时给出已试次数；未碰与已淘汰都没有可再试的余量。 */
internal val PreviewEntryLookup.attemptsOrNull: Int?
    get() = (this as? PreviewEntryLookup.Recorded)?.state?.attempts
/** 上次失败落在的那一环；没有失败记录时为 null。 */
internal val PreviewEntryLookup.failedStageOrNull: PreviewFailureStage?
    get() = ((this as? PreviewEntryLookup.Recorded)?.state?.result as? PreviewEntryResult.Failed)?.stage

/**
 * 抽帧状态表：一个条目一份状态，按最近使用排序保留有限条数。
 *
 * 容量满时淘汰最久未用的一条，其余记录的状态保持不动；记录满不再整体清空。
 * 淘汰掉的键另记一份，查询据此与「本次没碰过」区分；无图记忆过期只让无图不再命中，记录本身留下。
 */
internal class PreviewEntryStates(
    private val limit: Int = DEFAULT_LIMIT,
    private val clock: () -> Long = { systemMonotonicMillis() },
) {

    private val lock = Any()

    /** 键到状态；按最近使用排序，队首最久未用。 */
    private val states = LinkedHashMap<String, PreviewEntryState>()

    /** 已淘汰的键，按淘汰顺序限量保留；有它才说明这一条本次运行碰过。 */
    private val evictedKeys = LinkedHashSet<String>()

    /** 查条目状态；有记录时刷新最近使用顺序。 */
    fun lookup(key: String): PreviewEntryLookup = synchronized(lock) { lookupLocked(key) }

    /** 取条目状态，没有记录时新建；记录满时先淘汰最久未用的一条。 */
    fun stateFor(key: String): PreviewEntryState = synchronized(lock) {
        val existing = states.remove(key)
        if (existing != null) {
            states[key] = existing
            return existing
        }
        evictedKeys.remove(key)
        PreviewEntryState().also { state ->
            states[key] = state
            while (states.size > limit) evictLocked(states.keys.first())
        }
    }

    /** 是否记着「确认无图」且未过期。 */
    fun isNoImageRemembered(key: String): Boolean =
        (lookup(key) as? PreviewEntryLookup.Recorded)?.state?.isNoImageFresh(clock()) == true

    /** 记下「确认无图」；到期后重新按可能有图处理。 */
    fun rememberNoImage(key: String) {
        stateFor(key).recordNoImage(clock() + PreviewEntryState.NO_IMAGE_TTL_MILLIS)
    }

    /** 淘汰最久未用的一条：记录丢掉，只留键说明它本次运行碰过。 */
    private fun evictLocked(key: String) {
        states.remove(key)
        evictedKeys.add(key)
        while (evictedKeys.size > limit) evictedKeys.remove(evictedKeys.first())
    }

    private fun lookupLocked(key: String): PreviewEntryLookup {
        val state = states.remove(key)
        if (state != null) {
            states[key] = state
            return PreviewEntryLookup.Recorded(state)
        }
        return if (key in evictedKeys) PreviewEntryLookup.Evicted else PreviewEntryLookup.Untouched
    }

    companion object {
        /** 状态记录上限；超出时逐条淘汰最久未用的一条。 */
        const val DEFAULT_LIMIT = 512
    }
}
