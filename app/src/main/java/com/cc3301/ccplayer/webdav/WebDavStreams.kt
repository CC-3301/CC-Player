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
 * 探测打开的读句柄交给播放下一个请求复用，探测不再产生一次被丢弃的连接；
 * 预置句柄的登记、顶替与作废后的关闭都由回环条目的预置槽处理，这里只提供打开函数。
 */
class WebDavStreams(
    private val transport: WebDavTransport,
    private val locator: WebDavLocator,
    private val server: LoopbackStreamServer,
) : NetworkSource {

    /** 登记一次准备：调用方只提供打开读句柄的挂起函数。 */
    override fun prepare(location: String): PreparedSource {
        val handoff = server.prepareHandoff(location) {
            val target = targetOf(location)
            transport.openRead(target.url, target.username, target.password, size = 0)
        }
        return object : PreparedSource {
            override suspend fun probe(location: String) = handoff.probe()

            override fun discard() = handoff.discard()
        }
    }

    /** 由回环条目在 IO 线程调用；探测留好的句柄优先由回环条目复用。 */
    override fun open(location: String): ByteSource = runBlocking {
        val target = targetOf(location)
        NetworkReadPriority.shared.wrap(
            transport.openRead(target.url, target.username, target.password, size = 0),
            ReadKind.Playback,
        )
    }

    private suspend fun targetOf(location: String): WebDavTarget =
        locator.locate(location)
            ?: throw MediaSourceException(MediaFailure.NotFound, "没有对应的网络源书签：$location")
}
