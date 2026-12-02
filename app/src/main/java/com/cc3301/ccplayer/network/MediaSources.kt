package com.cc3301.ccplayer.network

import com.cc3301.ccplayer.diagnostics.DiagnosticsLog
import com.cc3301.ccplayer.diagnostics.NoDiagnosticsLog
import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.MediaFileTree
import com.cc3301.ccplayer.library.MediaSourceException
import com.cc3301.ccplayer.library.NetworkMediaReads
import com.cc3301.ccplayer.library.schemeOf
import com.cc3301.ccplayer.streaming.ByteSource
import com.cc3301.ccplayer.streaming.LoopbackStreamServer

/** 一个网络协议在四个接缝上的实现：目录文件树、预览随机读、播放打开器与地址校验。 */
class ProtocolSources(
    /** 目录文件树。 */
    val tree: MediaFileTree,
    /** 预览随机读。 */
    val reads: NetworkMediaReads,
    /** 地址校验。 */
    val verifier: NetworkSourceVerifier,
    /** 播放打开器：探测留下的读句柄要交回本段播放的回环服务端，所以按服务端现建。 */
    val openPlayback: (LoopbackStreamServer) -> NetworkSource,
)

/**
 * 媒体来源装配：本地一项，网络方案各一项，协议到实现的映射只有这一张表。
 *
 * 目录、预览读、播放打开器与地址校验都从这里按方案分派；各协议用哪套实现在应用启动处
 * 装配一次。回环代理按播放会话建立，因此表里存播放打开器的构造而不是现成实例；
 * 同一协议登记在它的多个方案下时共用一条回环服务端。
 */
class MediaSources(
    private val localTree: MediaFileTree,
    private val byScheme: Map<String, ProtocolSources>,
    private val diagnostics: DiagnosticsLog = NoDiagnosticsLog,
) : MediaFileTree, NetworkMediaReads, NetworkSourceVerifier {

    override suspend fun resolve(location: String): MediaFile? = treeFor(location)?.resolve(location)

    override suspend fun children(directory: MediaFile): List<MediaFile> =
        treeFor(directory.location)?.children(directory)
            ?: throw MediaSourceException(MediaFailure.NotFound, "没有能处理这个位置的文件树：${directory.location}")

    override suspend fun openRead(location: String, size: Long): ByteSource =
        byScheme[schemeOf(location)]?.reads?.openRead(location, size)
            ?: throw MediaSourceException(MediaFailure.NotFound, "没有能处理这个位置的网络源：$location")

    override suspend fun verify(url: String, username: String, password: String) {
        val sources = byScheme[schemeOf(url)]
            ?: throw MediaSourceException(MediaFailure.NotFound, "不支持的网络源地址：$url")
        sources.verifier.verify(url, username, password)
    }

    /** 一段播放会话的回环代理：每段播放一条，离开播放页关闭。 */
    fun playbackStreams(): NetworkStreams {
        val servers = byScheme.values.distinct().associateWith { LoopbackStreamServer(diagnostics = diagnostics) }
        return LoopbackNetworkStreams(
            byScheme.mapValues { (_, sources) ->
                val server = servers.getValue(sources)
                ProtocolStreams(sources.openPlayback(server), server)
            },
        )
    }

    private fun treeFor(location: String): MediaFileTree? =
        if (schemeOf(location) == SAF_SCHEME) localTree else byScheme[schemeOf(location)]?.tree

    private companion object {
        /** 本地 SAF 位置的方案名。 */
        const val SAF_SCHEME = "content"
    }
}
