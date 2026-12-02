package com.cc3301.ccplayer.network

import com.cc3301.ccplayer.streaming.ByteSource
import com.cc3301.ccplayer.streaming.LoopbackStreamServer

/**
 * 一个网络协议在播放读路径上的实现：起播前试连，并把位置打开成字节源。
 *
 * 只提供动作，不持有句柄：字节源一律登记到回环条目，由回环条目摘走并关闭。
 */
interface NetworkSource {

    /** 登记一次准备：起播前试连，能复用的句柄放进回环条目。 */
    fun prepare(location: String): PreparedSource

    /** 打开这个位置的字节源；由回环条目在 IO 线程调用。 */
    fun open(location: String): ByteSource
}

/** 一个网络协议在播放读路径上的接入：打开器与它名下的回环条目。 */
class ProtocolStreams(
    val source: NetworkSource,
    val server: LoopbackStreamServer,
)
