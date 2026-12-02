package com.cc3301.ccplayer.network

import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaSourceException
import com.cc3301.ccplayer.library.schemeOf
import com.cc3301.ccplayer.streaming.LoopbackStreamServer

/**
 * 网络源字节源的所有权与归还：保留集合的差集、按协议分派与关源都在这一个 module 里收尾。
 *
 * 位置按方案分派给各协议；字节源只由它名下的回环条目持有，协议适配只提供试连与打开。
 */
class LoopbackNetworkStreams(private val protocolsByScheme: Map<String, ProtocolStreams>) :
    NetworkStreams {

    /** 上一版保留集合：集合未变化时不动作，只处理被移出集合的位置。 */
    private var retained: Set<String> = emptySet()

    /** 先登记回环条目再试连：探测预置的句柄要放进这条流里。 */
    override fun prepare(location: String): PreparedSource {
        val protocol = protocolFor(location)
        serve(protocol, location)
        return protocol.source.prepare(location)
    }

    /** 位置对应的本机地址：条目按位置复用，字节源在第一个请求到来时才建立。 */
    override fun urlFor(location: String): String = serve(protocolFor(location), location)

    /** 差集在这里：只把被移出集合的位置交给它名下协议的回环条目摘走。 */
    override fun retain(locations: Set<String>) {
        if (locations == retained) return
        val dropped = retained - locations
        retained = locations
        dropped.forEach { location -> protocolFor(location).server.retain(locations) }
    }

    /** 同一个协议登记在多个方案下时只丢弃一次。 */
    override fun discardByteSources() {
        servers().forEach { server -> server.discardSources() }
    }

    /** 同一个协议登记在多个方案下时只关一次。 */
    override fun close() {
        servers().forEach { server -> server.close() }
    }

    /** 登记一条回环条目，返回播放器可用的本机地址。 */
    private fun serve(protocol: ProtocolStreams, location: String): String =
        protocol.server.serve(location) { protocol.source.open(location) }

    private fun servers(): Set<LoopbackStreamServer> =
        protocolsByScheme.values.mapTo(LinkedHashSet()) { it.server }

    private fun protocolFor(location: String): ProtocolStreams =
        protocolsByScheme[schemeOf(location)]
            ?: throw MediaSourceException(MediaFailure.NotFound, "没有能处理这个位置的网络源：$location")
}
