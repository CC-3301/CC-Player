package com.cc3301.ccplayer.network

/** 网络源的两个接入协议：同一协议可以有多个方案（WebDAV 的 http 与 https），实现只有一份。 */
enum class NetworkProtocol { Smb, WebDav }
