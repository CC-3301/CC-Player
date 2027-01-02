package com.cc3301.ccplayer.network

/**
 * 本次播放会话的网络字节源出口与会话：入口准备可先取用同一份，播放服务持有并随服务销毁关闭，
 * 不随播放页销毁释放，关闭小窗后网络源仍能继续读取（ADR-0066）。
 */
class PlaybackSourceSession(private val open: () -> NetworkStreams) {

    private var streams: NetworkStreams? = null

    /** 当前会话的回环代理：还没有时新建；关闭后再次取用会新建一份。 */
    @Synchronized
    fun streams(): NetworkStreams = streams ?: open().also { streams = it }

    /** 丢弃已建立的字节源；还没建过时返回 false。 */
    @Synchronized
    fun discardByteSources(): Boolean {
        val current = streams ?: return false
        current.discardByteSources()
        return true
    }

    /** 声明此刻仍需保留的媒体位置；还没建过时不处理。 */
    @Synchronized
    fun retain(locations: Set<String>) {
        streams?.retain(locations)
    }

    /** 关闭并摘除当前会话的回环代理：返回被关闭的实例，还没建过返回 null。 */
    @Synchronized
    fun close(): NetworkStreams? {
        val current = streams
        streams = null
        return current
    }
}
