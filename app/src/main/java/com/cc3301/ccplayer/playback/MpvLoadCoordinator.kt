package com.cc3301.ccplayer.playback

/** 一次 loadfile 的目标与代际；URL 与序号总是成对使用。 */
internal data class LoadSpec(val url: String, val token: Int)

/** 一次可上报的 ready 信号：产生它的加载与 seek 序号。 */
internal data class ReadySignal(val spec: LoadSpec, val serial: Int)

/**
 * 一次 END_FILE 的判定结果与它归属的加载。
 * [spec] 为 null 表示队列里已找不到对应加载（丢弃死代际后的迟到结束），此时失败也不上报。
 */
internal data class LoadEnd(val end: MpvLoadCoordinator.End, val spec: LoadSpec?)

/** 一条 SEEK 事件消费到的序号；坟标只占位消费，不改写 ready 的 accepted 序号。 */
internal data class ConsumedSeek(
    val serial: Int,
    val tombstone: Boolean,
    /** 消费的是本次刷新自己的序号。 */
    val refresh: Boolean = false,
)

/**
 * 引擎加载事件的唯一临界区：文件结束判定、在途加载、加载令牌、seek 序号与刷新序号都在这里。
 *
 * mpv 的事件不带文件标识：`loadfile replace` 会给被替换的旧文件发 END_FILE；
 * 新加载被中止时（例如切集中返回取消）也会给在途文件发 END_FILE；
 * 加载失败则只有 END_FILE、没有 FILE_LOADED。这里用“待吞的结束事件计数”
 * 把旧代际的结束事件先消耗掉，再用当前代际是否已 FILE_LOADED 判断是否失败。
 * 自然播完不使用 END_FILE，只由 `eof-reached` 属性单独上报。
 *
 * 加载令牌、seek 序号与刷新序号都由本类分配，同一把锁内生效：
 * start 重置序号与 ready 校验占槽不会交错，旧代际 ready 无法占新代际的槽。
 * 控制层线程调用 start/stop，mpv 事件线程调用其余方法，所有方法同步。
 */
internal class MpvLoadCoordinator(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    private enum class FileState { Idle, Loading, Loaded }

    /** 文件结束判定：本轮加载是否已 FILE_LOADED。 */
    private var fileState = FileState.Idle

    /**
     * 已被新 loadfile 命令取代、但还没收到 END_FILE 的旧文件数量。
     * 每个新 start 都会给上一个在途/已加载文件记一次。
     */
    private var pendingEnds = 0

    /** 本轮加载是否已上报过自然播完；eof-reached 重复变 true 时不再重复上报。 */
    private var ended = false

    /** 显式 stop 之后、下一次 start 之前，所有 END_FILE 都不算播放结果。 */
    private var stopping = false

    /**
     * 加载看护丢弃死代际后置位：之后迟到的 END_FILE 不改变状态，
     * 直到下一次 FILE_LOADED 成功，避免死代际的结束把恢复加载判成失败。
     */
    private var discardBarrier = false

    /** 在途加载：按命令顺序，FILE_LOADED 按目标路径匹配。 */
    private val pendingLoads = ArrayDeque<LoadSpec>()

    /**
     * 结束队列：被新加载取代或停止的在途文件不会再有 FILE_LOADED，只会先来一次 END_FILE。
     * 按命令顺序记录每个将要结束的文件，用它把对应在途加载移出。
     */
    private val endingLoads = ArrayDeque<LoadSpec>()

    private var current: LoadSpec? = null

    /** 加载令牌的分配点：每次 start 取一个新令牌，URL 与令牌成对使用。 */
    private var loadToken = 0

    /** 已确认 FILE_LOADED 的加载；后续 ready 事件沿用这份快照。 */
    @Volatile
    private var loaded: LoadSpec? = null

    /** 本次加载已发放的 seek 序号；序号在入队时预留，命令真正下发后才进待认队列。 */
    private var seekSerial = 0

    /** 已下发、还在等 MPV_EVENT_SEEK 的序号，按命令顺序。 */
    private val pendingSeeks = ArrayDeque<Int>()

    /** 坟标序号：仍占队列位、仍消费一条 SEEK 事件，但不改写 accepted。 */
    private val tombstones = mutableSetOf<Int>()

    /** 坟标超过等待窗口仍未等到事件的时间点；到点后由下一次预留回收。 */
    private val tombstoneExpiries = mutableMapOf<Int, Long>()

    /** 当前 ready 使用的序号；0 表示本代还没有 SEEK 事件。 */
    private var accepted = 0
    private var lastReconfigSerial = -1
    private var lastRestartSerial = -1

    /** 本次位置中性刷新预留的 seek 序号；与序号队列在同一临界区内更新。 */
    private val refreshSeek = MpvRefreshSeek()

    /** 本轮加载是否已 FILE_LOADED；未加载或只在途时 ready 不能上报。 */
    @get:Synchronized
    val isFileLoaded: Boolean get() = fileState == FileState.Loaded

    /** 新的 loadfile：重置 ready 序号与文件判定，登记在途加载。 */
    @Synchronized
    fun start(url: String): LoadSpec {
        refreshSeek.discard()
        stopping = false
        if (fileState != FileState.Idle) pendingEnds++
        fileState = FileState.Loading
        ended = false
        // 新文件开始加载：丢弃上一轮未等到 SEEK 事件的序号，接受序号从头开始。
        seekSerial = 0
        pendingSeeks.clear()
        tombstones.clear()
        tombstoneExpiries.clear()
        accepted = 0
        lastReconfigSerial = -1
        lastRestartSerial = -1
        // 上一次加载的文件之后会来一次 END_FILE。
        current?.let { endingLoads.addLast(it) }
        val spec = LoadSpec(url, ++loadToken)
        current = spec
        loaded = null
        pendingLoads.addLast(spec)
        return spec
    }

    @Synchronized
    fun stop() {
        // 在途加载不会再有 FILE_LOADED，正在播放的文件会来一次 END_FILE。
        current?.let { endingLoads.addLast(it) }
        current = null
        loaded = null
        pendingLoads.clear()
        // 停止前被替换的在途加载同样会产生结束事件，已有的待吞计数必须保留。
        if (fileState != FileState.Idle) pendingEnds++
        fileState = FileState.Idle
        ended = false
        stopping = true
    }

    /** 加载看护恢复前丢弃死代际，并归零结束计数，避免吞掉恢复文件的自然结束。 */
    @Synchronized
    fun discardInFlight() {
        current = null
        loaded = null
        pendingLoads.clear()
        endingLoads.clear()
        fileState = FileState.Idle
        pendingEnds = 0
        ended = false
        stopping = false
        discardBarrier = true
    }

    /**
     * FILE_LOADED 归属：按 mpv path 找到在途加载。
     * 还有旧文件的 END_FILE 未消化时，只有同 URL 的迟到事件必须拒绝（path 无法区分新旧代际）；
     * 不同 URL 的最终目标可以提前接管，避免被取代目标的迟到 END_FILE 卡住连续切集。
     *
     * 连续切集时前一个目标可能还没发出 END_FILE，它的 FILE_LOADED 也不会再来：
     * 按 path 直接取出最终目标，把它前面的死代际移出待加载队列（结束事件仍由结束队列消化）。
     * 找不到匹配项时保留队列：停止后迟到的旧 FILE_LOADED 不能占掉新加载的位置。
     */
    @Synchronized
    fun onFileLoaded(path: String?): LoadSpec? {
        val pending = pendingLoads.firstOrNull { isTargetPath(it.url, path) } ?: return null
        if (pendingEnds > 0 && endingLoads.any { it.url == pending.url }) return null
        val index = pendingLoads.indexOfFirst { isTargetPath(it.url, path) }
        if (index < 0) return null
        repeat(index) { pendingLoads.removeFirst() }
        val spec = pendingLoads.removeFirst()
        loaded = spec
        // 停止之后迟到的 FILE_LOADED 同样拒绝。
        if (stopping) return null
        fileState = FileState.Loaded
        ended = false
        discardBarrier = false
        return spec
    }

    /** END_FILE 只用来区分替换与失败；自然播完已由 [onEofChanged] 上报。 */
    @Synchronized
    fun onEndFile(): LoadEnd {
        val end = when {
            // 丢弃死代际后，迟到的结束事件不能作用到恢复加载。
            discardBarrier -> End.Replaced
            pendingEnds > 0 -> {
                pendingEnds--
                End.Replaced
            }
            // 停止前就被替换的在途加载会漏吞，剩余结束事件按替换消化。
            stopping -> {
                fileState = FileState.Idle
                ended = false
                End.Replaced
            }
            else -> {
                // 播完后 keep-open 仍停在末帧；后续 END_FILE 只是卸载，不是失败。
                val alreadyEnded = ended
                fileState = FileState.Idle
                ended = false
                if (alreadyEnded) End.Ended else End.Failed
            }
        }
        // 被替换的结束属于结束队列；当前文件的自然卸载与失败都要清掉当前代际，
        // 否则迟到的 ready 仍会被当成这轮加载的有效信号。
        val endedLoad = if (end == End.Replaced) {
            endingLoads.removeFirstOrNull() ?: return LoadEnd(end, null)
        } else {
            current
        }
        if (endedLoad != null) pendingLoads.remove(endedLoad)
        if (current === endedLoad) current = null
        if (loaded === endedLoad) loaded = null
        return LoadEnd(end, endedLoad)
    }

    /** 下一条即将开始加载的令牌；START_FILE 的事件不带文件标识，按命令顺序归属队首。 */
    @Synchronized
    fun pendingLoadToken(): Int? = pendingLoads.firstOrNull()?.token

    /** 预留本代的一个 seek 序号；ready 带回的序号与它相等才算这一跳之后的信号。 */
    @Synchronized
    fun reserveSeekSerial(): Int {
        recycleExpiredTombstones(nowMillis())
        return ++seekSerial
    }

    /** 刷新命令下发前预留序号：回收过期坟标、预留、登记下发与归属都在同一临界区。 */
    @Synchronized
    fun beginRefreshSeek(): Int {
        recycleExpiredTombstones(nowMillis())
        val serial = ++seekSerial
        refreshSeek.begin(serial)
        pendingSeeks.addLast(serial)
        return serial
    }

    /** 命令下发失败、新加载、停止或释放：刷新序号确定不会再产生事件，直接从队列撤掉。 */
    @Synchronized
    fun discardRefreshSeek() {
        refreshSeek.discard()?.let { discardIssued(it) }
    }

    /** 刷新不再需要（翻转、分离或画面已由播放推进确认）：命令可能已在路上，序号保留队列位作坟标。 */
    @Synchronized
    fun cancelRefreshSeek(): Int? {
        val tombstone = refreshSeek.cancel(nowMillis()) ?: return null
        registerTombstone(tombstone.serial, tombstone.expiresAtMillis)
        return tombstone.serial
    }

    /** 刷新序号等待窗口到点：登记坟标，迟到的事件只消费它自己。 */
    @Synchronized
    fun onRefreshTimeout(serial: Int): Int? {
        val tombstone = refreshSeek.onTimeout(serial, nowMillis()) ?: return null
        registerTombstone(tombstone.serial, tombstone.expiresAtMillis)
        return tombstone.serial
    }

    /** 一条 seek 命令已下发：序号进入待认队列，ready 按它认这一跳。 */
    @Synchronized
    fun onSeekIssued(serial: Int) {
        pendingSeeks.addLast(serial)
    }

    /**
     * 改写后的再次下发：旧序号换成新序号。
     * 被替换的那条命令可能不再产生 SEEK 事件，按「一事件一序号」消费会让之后每次落定都错位；
     * 替换登记后，只来一条事件与两条事件都对齐到新序号。
     */
    @Synchronized
    fun onSeekReissued(previousSerial: Int, serial: Int) {
        pendingSeeks.remove(previousSerial)
        pendingSeeks.addLast(serial)
    }

    /**
     * 一轮跳转开始：离开片尾与序号登记是两件事，每条真正下发的命令都要做一次。
     * 真正离开 EOF 后允许同一代际再次上报自然播完；单纯 eof=false 可能只是卸载前的属性回落，不能重置。
     */
    @Synchronized
    fun onSeekStarted() {
        if (fileState == FileState.Loaded) ended = false
    }

    /** 队列弹出与刷新归属结算在同一临界区，取消/超时不会插在两者之间。 */
    @Synchronized
    fun onSeekEvent(): ConsumedSeek? {
        val consumed = pendingSeeks.removeFirstOrNull()?.let { serial ->
            tombstoneExpiries.remove(serial)
            if (tombstones.remove(serial)) {
                ConsumedSeek(serial, tombstone = true)
            } else {
                accepted = serial
                ConsumedSeek(serial, tombstone = false)
            }
        }
        val refresh = refreshSeek.onSeekConsumed(consumed?.serial)
        return consumed?.copy(refresh = refresh)
    }

    /** 当前 ready 使用的序号；刷新回执按它认自己那一跳。 */
    @Synchronized
    fun acceptedSeekSerial(): Int = accepted

    /** 本条 ready 属于刷新自己的序号时消费掉这次回执；序号比较与认领在同一临界区。 */
    @Synchronized
    fun claimRefreshReceipt(): Int? = refreshSeek.claimReceipt(accepted)

    /** 当前 ready 序号是不是刷新自己的；用于拦住刷新自己的重配 ready。 */
    @Synchronized
    fun isRefreshSeekCurrent(): Boolean = refreshSeek.isCurrent(accepted)

    /** 自然播完时返回产生它的加载令牌；旧代际或重复上报返回 null。 */
    @Synchronized
    fun onEofChanged(value: Boolean): Int? {
        if (fileState != FileState.Loaded) return null
        if (!value) return null
        if (ended) return null
        ended = true
        return currentLoaded()?.token
    }

    /** 当前已加载的加载令牌；用于给出帧信号带上代际。 */
    @Synchronized
    fun currentLoadedToken(): Int? = currentLoaded()?.token

    /** 本次会话的加载目标：最近一次 loadfile 的 URL 与令牌；没有会话时为空。 */
    @Synchronized
    fun currentTarget(): LoadSpec? = current

    /** 代际校验与占槽在同一临界区；旧代际 ready 不占当前代际的槽。 */
    @Synchronized
    fun acceptReady(needsFrameConfirmation: Boolean): ReadySignal? {
        val spec = currentLoaded() ?: return null
        val serial = acceptReadySerial(needsFrameConfirmation) ?: return null
        return ReadySignal(spec, serial)
    }

    /** 释放时清空全部代际状态。 */
    @Synchronized
    fun reset() {
        refreshSeek.discard()
        current = null
        loaded = null
        pendingLoads.clear()
        endingLoads.clear()
        fileState = FileState.Idle
        pendingEnds = 0
        ended = false
        stopping = false
        discardBarrier = false
        seekSerial = 0
        pendingSeeks.clear()
        tombstones.clear()
        tombstoneExpiries.clear()
        accepted = 0
        lastReconfigSerial = -1
        lastRestartSerial = -1
    }

    /** 已加载且仍是当前代际；旧代际的 FILE_LOADED 不满足，ready 不能上报。 */
    private fun currentLoaded(): LoadSpec? = loaded?.takeIf { it === current }

    /** 本次 ready 的序号；同一序号内同类信号重复时返回 null。 */
    private fun acceptReadySerial(needsFrameConfirmation: Boolean): Int? {
        if (needsFrameConfirmation) {
            if (lastReconfigSerial == accepted) return null
            lastReconfigSerial = accepted
        } else {
            if (lastRestartSerial == accepted) return null
            lastRestartSerial = accepted
        }
        return accepted
    }

    /** 命令下发失败或恢复结束：撤掉这条不会再等的序号，后续事件不会错位。 */
    private fun discardIssued(serial: Int) {
        pendingSeeks.remove(serial)
        tombstones.remove(serial)
        tombstoneExpiries.remove(serial)
    }

    /** 超时未等到 SEEK：保留队列位作坟标，迟到的 SEEK 只消费它自己，不吃下一条真实 seek。 */
    private fun registerTombstone(serial: Int, expiresAtMillis: Long) {
        if (!pendingSeeks.contains(serial)) return
        tombstones.add(serial)
        tombstoneExpiries[serial] = expiresAtMillis
    }

    /**
     * 下一次预留序号前回收已经到期的坟标：登记后 3 秒内仍可能被迟到事件消费，
     * 超过 3 秒仍没有事件才认定它不会再来，否则坟标会一直占住队首、吞掉新命令的 SEEK 事件。
     * 只回收队首连续的坟标。
     */
    private fun recycleExpiredTombstones(nowMillis: Long) {
        while (true) {
            val head = pendingSeeks.firstOrNull() ?: return
            val expiresAt = tombstoneExpiries[head] ?: return
            if (nowMillis <= expiresAt) return
            pendingSeeks.removeFirst()
            tombstones.remove(head)
            tombstoneExpiries.remove(head)
        }
    }

    enum class End { Replaced, Ended, Failed }
}
