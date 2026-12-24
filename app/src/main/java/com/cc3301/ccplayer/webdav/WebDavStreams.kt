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
        val preparedLocation = location
        val handoff = server.prepareHandoff(preparedLocation) {
            val target = targetOf(preparedLocation)
            transport.openRead(target.url, target.username, target.password, size = 0)
        }
        return object : PreparedSource {
            override suspend fun probe(location: String) {
                // 预置槽按登记位置持有，试连换了位置就不能把句柄交进别的位置或留在无人取用的槽里。
                if (location != preparedLocation) {
                    throw MediaSourceException(MediaFailure.NotFound, "探测位置与登记位置不一致：$location")
                }
                handoff.probe()
            }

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
