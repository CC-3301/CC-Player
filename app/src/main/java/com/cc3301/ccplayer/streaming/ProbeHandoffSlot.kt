package com.cc3301.ccplayer.streaming

/** 一次探测交接的凭证：只认自己这一次登记。 */
internal interface ProbeHandoff {

    /** 试连一次：已有可用源时不再打开，打开的句柄交给预置槽。 */
    suspend fun probe()

    /** 本次准备作废：只丢掉自己登记的句柄。 */
    fun discard()
}

/**
 * 探测交接的预置槽：登记、交入、取用、放弃与关闭都在这里。
 *
 * 一次准备登记成一张凭证；被顶替、作废之后迟到或取用发现陈旧的句柄都交给关源线程关闭。
 * 锁内只做状态搬移：调用 [ByteSource] 的打开、关闭与协议读取都在锁外。
 *
 * @param freshSource 这条流是否已有可直接复用的源；读条目事实，不取锁。
 * @param closeInBackground 把句柄交给关源线程关闭；调用线程只派发。
 */
internal class ProbeHandoffSlot(
    private val freshSource: () -> Boolean,
    private val closeInBackground: (ByteSource) -> Unit,
) {
    private val lock = Any()

    /** 当前预置句柄与登记它那张凭证；只由本人覆盖或取用，归还路径不摘。 */
    private var prepared: ByteSource? = null
    private var owner: Registration? = null

    /** 流已关闭：不再收下新的登记。 */
    private var closed = false

    /** 登记一次准备；[open] 只在 probe 需要时调用。 */
    fun register(open: suspend () -> ByteSource): ProbeHandoff = Registration(open)

    /**
     * 取用预置句柄：没有或流已陈旧时返回 null。
     * [expired] 为真时取出的句柄不交给播放，交给关源线程关闭。
     */
    fun take(expired: Boolean): ByteSource? {
        val current = synchronized(lock) { takePreparedLocked() } ?: return null
        if (expired) {
            closeInBackground(current)
            return null
        }
        return current
    }

    /** 流关闭：不再收下新的登记，返回槽里的句柄由调用方在锁外关闭。 */
    fun close(): ByteSource? = synchronized(lock) {
        closed = true
        takePreparedLocked()
    }

    /** 原子摘走预置句柄并清掉登记它的凭证；调用方须持 [lock]。 */
    private fun takePreparedLocked(): ByteSource? {
        val current = prepared ?: return null
        prepared = null
        owner = null
        return current
    }

    companion object {
        /**
         * 没有预置槽可交入时的探测凭证：照常试连，打开的句柄直接交给关源线程关闭，不缓存。
         * 用于这条流还没有条目或条目已随服务关闭的登记。
         */
        fun withoutSlot(
            open: suspend () -> ByteSource,
            closeInBackground: (ByteSource) -> Unit,
        ): ProbeHandoff = object : ProbeHandoff {
            override suspend fun probe() {
                closeInBackground(open())
            }

            override fun discard() = Unit
        }
    }

    private inner class Registration(private val open: suspend () -> ByteSource) : ProbeHandoff {

        /** 本次准备已作废：之后回来的打开不再登记。 */
        private var discarded = false

        override suspend fun probe() {
            // 这条流已有可用的源：播放会直接复用它，再存一条没人取的句柄只会等过期。
            if (freshSource()) return
            val opened = open()
            var replaced: ByteSource? = null
            val accepted = synchronized(lock) {
                if (closed || discarded) {
                    false
                } else {
                    replaced = prepared
                    prepared = opened
                    owner = this
                    true
                }
            }
            if (!accepted) {
                closeInBackground(opened)
                return
            }
            replaced?.let(closeInBackground)
        }

        override fun discard() {
            val mine = synchronized(lock) {
                discarded = true
                if (owner === this) takePreparedLocked() else null
            }
            mine?.let(closeInBackground)
        }
    }
}
