package com.cc3301.ccplayer.network

import java.io.Closeable

/**
 * 网络媒体播放接缝：把网络位置映到本机回环地址，播放核心只拿到本机地址。
 *
 * 各协议各自实现打开与试连，句柄只由回环条目持有；保留集合的差集、协议分派与关源
 * 都在 [LoopbackNetworkStreams] 一处收尾。
 */
interface NetworkStreams : Closeable {

    /** 登记回环条目与一次准备，返回这次准备的所有权凭证；取消打开时用它只丢弃本次准备的句柄。 */
    fun prepare(location: String): PreparedSource

    /** 位置对应的本机地址。 */
    fun urlFor(location: String): String

    /** 声明此刻仍需保留的媒体位置：不在集合里的已就绪源当场摘走，在关源线程关闭；地址保留。 */
    fun retain(locations: Set<String>)

    /** 丢弃已建立的字节源；之后的请求重新建立。退到后台后底层连接可能已失效。 */
    fun discardByteSources()
}

/**
 * 一次探测交接的所有权凭证：由发起方在探测前登记，作废时只丢弃本次准备的句柄。
 * 已经预置的句柄丢掉；还在途的打开回来时自己关掉；槽里换成别人那次准备的句柄就不动它。
 */
interface PreparedSource {

    /** 在这次准备名下试连一次；连不上或位置不属于任何书签时抛出来源失败异常。 */
    suspend fun probe(location: String)

    /** 本次准备作废。 */
    fun discard()
}
