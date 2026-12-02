package com.cc3301.ccplayer.webdav

import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaSourceException
import com.cc3301.ccplayer.network.NetworkSource
import com.cc3301.ccplayer.network.PreparedSource
import com.cc3301.ccplayer.streaming.ByteSource
import com.cc3301.ccplayer.streaming.LoopbackStreamServer
import com.cc3301.ccplayer.streaming.NetworkReadPriority
import com.cc3301.ccplayer.streaming.ReadKind
import kotlinx.coroutines.runBlocking

/**
 * 网络媒体播放接缝的 WebDAV 侧：把 WebDAV 位置打开成字节源，句柄交给回环条目持有。
 *
 * 探测打开的读句柄交给播放下一个请求复用，探测不再产生一次被丢弃的连接。
 */
class WebDavStreams(
    private val transport: WebDavTransport,
    private val locator: WebDavLocator,
    private val server: LoopbackStreamServer,
) : NetworkSource {

    override fun prepare(location: String): PreparedSource = Handoff(location)

    /** 由回环条目在 IO 线程调用；探测留好的句柄优先由回环条目复用。 */
    override fun open(location: String): ByteSource = runBlocking {
        val target = targetOf(location)
        NetworkReadPriority.shared.wrap(
            transport.openRead(target.url, target.username, target.password, size = 0),
            ReadKind.Playback,
        )
    }

    /**
     * 一次准备的所有权：只认自己这一次登记。
     * 作废只丢自己预置的句柄；打开回来时看到已作废就自己关掉；槽里换成别人那次准备的句柄就不动它。
     * 关闭都派到关源线程，界面线程不碰 I/O。
     */
    private inner class Handoff(private val location: String) : PreparedSource {

        /** 换槽与作废共用这把锁：句柄只有一边认领。 */
        private val lock = Any()

        /** 本次准备已作废：之后的打开回来不再登记。 */
        private var discarded = false

        /** 在这次准备名下试连一次：打开读句柄并交给回环条目留给播放复用。 */
        override suspend fun probe(location: String) {
            val target = targetOf(location)
            // 这条流已有可用的源：播放会直接复用它，再存一条没人取的句柄只会等过期。
            if (server.hasFreshSource(location)) return
            handOff(transport.openRead(target.url, target.username, target.password, size = 0))
        }

        /** 作废只摘走自己登记的那条；别人的登记不受影响。 */
        override fun discard() {
            val mine = synchronized(lock) {
                discarded = true
                server.takePrepared(location, this)
            }
            mine?.let { server.closeInBackground(it) }
        }

        /**
         * 打开完成：把它换进回环条目的预置槽。
         * 换槽与作废在同一把锁里：作废之后回来的句柄从这里直接丢掉，不外借给播放。
         * 顶替掉的旧句柄同样在关源线程关闭。
         */
        private fun handOff(opened: ByteSource) {
            val installed = synchronized(lock) {
                if (discarded) null else server.installPrepared(location, this, opened)
            }
            if (installed == null || !installed.accepted) {
                server.closeInBackground(opened)
                return
            }
            installed.replaced?.let { previous -> server.closeInBackground(previous) }
        }
    }

    private suspend fun targetOf(location: String): WebDavTarget =
        locator.locate(location)
            ?: throw MediaSourceException(MediaFailure.NotFound, "没有对应的网络源书签：$location")
}
