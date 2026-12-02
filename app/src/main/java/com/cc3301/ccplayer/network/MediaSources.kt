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
 * 媒体来源装配：一张按协议索引的实现表，每项打包该协议的文件树、预览读、播放打开器与地址校验。
 *
 * 同一协议登记在多个方案下时只占一项，实现与回环服务端都由表结构保证只有一份；方案到协议的
 * 映射另存一张表，文件树、预览读、播放打开器与地址校验都从这里按方案分派。各协议用哪套实现
 * 在应用启动处装配一次，本地 SAF 只参与文件树分派，不进网络表；回环代理按播放会话另建。
 */
class MediaSources(
    private val localTree: MediaFileTree,
    private val protocols: Map<NetworkProtocol, ProtocolSources>,
    private val schemes: Map<String, NetworkProtocol>,
    private val diagnostics: DiagnosticsLog = NoDiagnosticsLog,
) : MediaFileTree, NetworkMediaReads, NetworkSourceVerifier {

    override suspend fun resolve(location: String): MediaFile? =
        treeFor(schemeOf(location)).resolve(location)

    override suspend fun children(directory: MediaFile): List<MediaFile> =
        treeFor(schemeOf(directory.location)).children(directory)

    override suspend fun openRead(location: String, size: Long): ByteSource =
        sourcesFor(schemeOf(location)).reads.openRead(location, size)

    override suspend fun verify(url: String, username: String, password: String) =
        sourcesFor(schemeOf(url)).verifier.verify(url, username, password)

    /** 一段播放会话的回环代理：每段播放一条，离开播放页关闭；同一协议只有一条回环服务端。 */
    fun playbackStreams(): NetworkStreams {
        val streamsByProtocol = protocols.mapValues { (_, sources) ->
            val server = LoopbackStreamServer(diagnostics = diagnostics)
            ProtocolStreams(sources.openPlayback(server), server)
        }
        return LoopbackNetworkStreams(schemes.mapValues { (_, protocol) -> streamsByProtocol.getValue(protocol) })
    }

    /** 位置所属的文件树：本地方案走本地树，网络方案取它所属协议那一份。 */
    private fun treeFor(scheme: String): MediaFileTree =
        if (scheme == SAF_SCHEME) localTree else sourcesFor(scheme).tree

    /** 网络实现：方案查出协议，再取表里那唯一一份；四个接缝共用这一条，未登记的方案按找不到处理。 */
    private fun sourcesFor(scheme: String): ProtocolSources {
        val protocol = schemes[scheme]
            ?: throw MediaSourceException(MediaFailure.NotFound, "没有能处理这个方案的网络源：$scheme")
        return protocols.getValue(protocol)
    }

    private companion object {
        /** 本地 SAF 位置的方案名。 */
        const val SAF_SCHEME = "content"
    }
}
