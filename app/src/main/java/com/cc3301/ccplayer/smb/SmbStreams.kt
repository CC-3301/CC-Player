package com.cc3301.ccplayer.smb

import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaSourceException
import com.cc3301.ccplayer.network.NetworkSource
import com.cc3301.ccplayer.network.PreparedSource
import com.cc3301.ccplayer.streaming.ByteSource
import com.cc3301.ccplayer.streaming.NetworkReadPriority
import com.cc3301.ccplayer.streaming.ReadKind
import kotlinx.coroutines.runBlocking

/**
 * 网络媒体播放接缝的 SMB 侧：把 SMB 位置打开成字节源，句柄交给回环条目持有。
 *
 * 探测与播放共用同一条会话，探测只做存活确认，播放不再完整握手一次。
 */
class SmbStreams(
    private val sessions: SmbSessions,
    private val locator: SmbLocator,
) : NetworkSource {

    /**
     * 登记一次准备。SMB 探测只取会话、播放复用同一条会话，没有要预置的读句柄，
     * 凭证只承载这一次试连。
     */
    override fun prepare(location: String): PreparedSource = object : PreparedSource {
        /** 起播前试连一次：会话建立或复用并做存活确认。 */
        override suspend fun probe(location: String) {
            sessions.probe(targetOf(location))
        }

        override fun discard() = Unit
    }

    /** 由回环条目在 IO 线程调用；播放读持有读取租约。 */
    override fun open(location: String): ByteSource = runBlocking {
        NetworkReadPriority.shared.wrap(sessions.openPlaybackRead(targetOf(location)), ReadKind.Playback)
    }

    private suspend fun targetOf(location: String): SmbTarget =
        locator.locate(location)
            ?: throw MediaSourceException(MediaFailure.NotFound, "没有对应的网络源书签：$location")
}
