package com.cc3301.ccplayer.smb

import com.cc3301.ccplayer.diagnostics.DiagnosticsLog
import com.cc3301.ccplayer.diagnostics.NoDiagnosticsLog
import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaSourceException
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMB2Packet
import com.hierynomus.mssmb2.SMB2PacketHeader
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.messages.SMB2Echo
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.protocol.commons.socket.ProxySocketFactory
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.PipeShare
import com.hierynomus.smbj.session.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** SMBJ 连接器：只协商 SMB2/3，随机读用按位置读的请求。 */
class SmbJConnector(
    config: SmbConfig = smb2OnlyConfig(),
    private val diagnostics: DiagnosticsLog = NoDiagnosticsLog,
) : SmbConnector {

    private val config = config

    /** 协商结果只记一次：方言与读上限不随重连变化，重复记只是刷日志。 */
    private val negotiateLogged = AtomicBoolean(false)

    /**
     * 每条共享传输自带一个客户端：smbj 的客户端按地址缓存连接，几个传输共用一个客户端时，
     * 本地已半死的连接会被当作可用发回来，关掉一条传输也会连带关掉别的传输。
     */
    override suspend fun connectTransport(host: String, port: Int): SmbTransport {
        val client = SMBClient(config)
        val connection = try {
            withContext(Dispatchers.IO) { client.connect(host, port) }
        } catch (cancellation: CancellationException) {
            closeQuietly(client)
            throw cancellation
        } catch (failure: Exception) {
            closeQuietly(client)
            throw failure.asSourceFailure("建连/协商", "连不上 SMB 服务器 $host:$port", diagnostics)
        }
        logNegotiated(connection)
        return SmbJTransport(host, client, connection, diagnostics)
    }

    /** 协商事实：方言决定最大读尺寸，SMB2.0.2 只有 64 KiB，块会退化为 64 KiB。 */
    private fun logNegotiated(connection: Connection) {
        if (!negotiateLogged.compareAndSet(false, true)) return
        runCatching { connection.negotiatedProtocol }.onSuccess { negotiated ->
            diagnostics.log {
                "SMB 建连: 方言 ${negotiated.dialect} maxReadSize ${negotiated.maxReadSize}"
            }
        }
    }

    /** 共享枚举走 IPC$ 上的 srvsvc 命名管道；SMBJ 没有现成接口，报文由 [SrvsvcShareEnum] 编解码。 */
    override suspend fun shares(host: String, port: Int, username: String, password: String?): List<String> =
        withContext(Dispatchers.IO) {
            val client = SMBClient(config)
            var connection: Connection? = null
            try {
                connection = client.connect(host, port)
                val session = connection.authenticate(authenticationOf(username, password))
                val ipc = session.connectShare(IPC_SHARE)
                if (ipc !is PipeShare) {
                    throw MediaSourceException(MediaFailure.Unknown, "服务器没有提供 $IPC_SHARE")
                }
                ipc.use { share ->
                    share.open(
                        SRVSVC_PIPE,
                        SMB2ImpersonationLevel.Impersonation,
                        EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                        null,
                        SMB2ShareAccess.ALL,
                        SMB2CreateDisposition.FILE_OPEN,
                        null,
                    ).use { pipe ->
                        SrvsvcShareEnum.ensureBound(pipe.transact(SrvsvcShareEnum.bindRequest()))
                        SrvsvcShareEnum.parseShares(pipe.transact(SrvsvcShareEnum.shareEnumRequest()))
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                throw failure.asSourceFailure("列举共享", "列不出 SMB 服务器 $host 的共享", diagnostics)
            } finally {
                runCatching { connection?.close() }
                closeQuietly(client)
            }
        }

    private fun closeQuietly(client: SMBClient) {
        runCatching { client.close() }
    }

    companion object {
        private const val IPC_SHARE = "IPC$"
        private const val SRVSVC_PIPE = "srvsvc"

        /** TCP 建连上限：由 socket 工厂给出，smbj 的 withTimeout 管不到建连。 */
        private const val CONNECT_TIMEOUT_MILLIS = 3_000

        /**
         * socket 空闲上限：阻塞读的等待上限，不是会话寿命。
         * 取值大于闲置回收窗口，闲置的会话不会因这个超时被当成断线；单次读另有 8 秒上限。
         */
        private const val SOCKET_IDLE_TIMEOUT_SECONDS = 150L

        /** 单次读请求上限：防挂死兜底，不是性能预期。 */
        private const val READ_TIMEOUT_SECONDS = 8L

        /** 单次写与命名管道事务上限：与单次读同一档。 */
        private const val REQUEST_TIMEOUT_SECONDS = 8L

        /** 只放 SMB2/3 方言并关掉 SMB1 多协议协商；分档超时见上。 */
        fun smb2OnlyConfig(): SmbConfig = SmbConfig.builder()
            .withDialects(
                SMB2Dialect.SMB_2_0_2,
                SMB2Dialect.SMB_2_1,
                SMB2Dialect.SMB_3_0,
                SMB2Dialect.SMB_3_0_2,
                SMB2Dialect.SMB_3_1_1,
            )
            .withMultiProtocolNegotiate(false)
            .withSocketFactory(ProxySocketFactory(CONNECT_TIMEOUT_MILLIS))
            .withSoTimeout(SOCKET_IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .withReadTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .withWriteTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .withTransactTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}

/** 一条共享传输：一个只服务这条传输的客户端，与它建好的连接。 */
private class SmbJTransport(
    private val host: String,
    private val client: SMBClient,
    private val connection: Connection,
    private val diagnostics: DiagnosticsLog,
) : SmbTransport {

    /** 协商出的单次读上限：随传输协商一次，这条传输上的各条会话共用。 */
    private val maxReadSize: Int = runCatching { connection.negotiatedProtocol.maxReadSize }.getOrDefault(0)

    /**
     * 本地连接是否还可写：只反映本端 socket 状态，对端已停止应答的半死连接仍为真。
     * 半死连接由取用前的存活确认暴露，这里不做远端探测。
     */
    override val writable: Boolean get() = connection.isConnected

    override suspend fun connectShare(share: String, username: String, password: String?): SmbConnection {
        val session = try {
            withContext(Dispatchers.IO) { connection.authenticate(authenticationOf(username, password)) }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            throw failure.asSourceFailure("认证", "SMB 认证失败：$host", diagnostics)
        }
        val diskShare = try {
            withContext(Dispatchers.IO) { session.connectShare(share) }
        } catch (cancellation: CancellationException) {
            runCatching { session.close() }
            throw cancellation
        } catch (failure: Exception) {
            runCatching { session.close() }
            throw failure.asSourceFailure("打开共享", "打开 SMB 共享失败：$host/$share", diagnostics)
        }
        if (diskShare !is DiskShare) {
            runCatching { session.close() }
            throw MediaSourceException(MediaFailure.NotFound, "共享不是目录共享：$share")
        }
        return SmbJConnection(session, diskShare, maxReadSize, connection.negotiatedProtocol.dialect)
    }

    override fun close() {
        runCatching { connection.close() }
        runCatching { client.close() }
    }
}

/** 一条共享会话：目录、句柄与存活确认都走这条会话；关闭只断会话，不断它下面的传输。 */
private class SmbJConnection(
    private val session: Session,
    private val share: DiskShare,
    private val maxReadSize: Int,
    private val dialect: SMB2Dialect,
) : SmbConnection {

    override suspend fun list(path: String): List<SmbEntry> = withContext(Dispatchers.IO) {
        try {
            share.list(path).mapNotNull { directoryEntry -> directoryEntry.toSmbEntry() }
        } catch (failure: Exception) {
            throw failure.asSourceFailure("读不了共享目录：$path")
        }
    }

    override suspend fun openRead(path: String): SmbReadHandle = withContext(Dispatchers.IO) {
        val file = try {
            share.openFile(
                path,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
        } catch (failure: Exception) {
            throw failure.asSourceFailure("打不开共享内文件：$path")
        }
        try {
            // 读尺寸按协商上限给出：底层不会按协商上限自动切分，超限的单次读会被服务端拒绝。
            SmbJReadHandle(file, maxReadSize = maxReadSize)
        } catch (failure: Exception) {
            runCatching { file.close() }
            throw failure.asSourceFailure("打不开共享内文件：$path")
        }
    }

    /**
     * 走会话级发送：签名与加密随会话走。
     * 写不出去或连接已断由发送抛出的传输异常带出；回包非成功按状态码报，两者由调用方按形态分类。
     */
    override suspend fun ping(timeoutMillis: Long) {
        withContext(Dispatchers.IO) {
            val echo: Future<SMB2Packet> = session.send(smbAliveCheckRequest(dialect, session.sessionId))
            val status = echo.get(timeoutMillis, TimeUnit.MILLISECONDS).header.statusCode
            if (status != NtStatus.STATUS_SUCCESS.value) {
                throw SMBApiException(status, SMB2MessageCommandCode.SMB2_ECHO, null)
            }
        }
    }

    override fun close() {
        runCatching { share.close() }
        runCatching { session.close() }
    }
}

private class SmbJReadHandle(
    private val file: File,
    override val maxReadSize: Int = 0,
) : SmbReadHandle {

    private val lock = Any()

    override val size: Long = file.length

    /** 同一句柄可能被多个连接并发读，读请求串行发出。 */
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = synchronized(lock) {
        val read = file.read(buffer, position, offset, length)
        if (read < 0) 0 else read
    }

    override fun close() {
        runCatching { file.close() }
    }
}

private fun authenticationOf(username: String, password: String?): AuthenticationContext =
    if (username.isEmpty()) {
        AuthenticationContext.guest()
    } else {
        AuthenticationContext(username, password.orEmpty().toCharArray(), null)
    }

private fun Throwable.asSourceFailure(
    stage: String,
    summary: String,
    diagnostics: DiagnosticsLog,
): MediaSourceException {
    if (this is MediaSourceException) return this
    diagnostics.log {
        "SMB 失败于$stage: ${this::class.java.simpleName}: $message"
    }
    return MediaSourceException(smbFailureOf(this), summary, this)
}

private fun Throwable.asSourceFailure(summary: String): MediaSourceException =
    if (this is MediaSourceException) this else MediaSourceException(smbFailureOf(this), summary, this)

private fun FileIdBothDirectoryInformation.toSmbEntry(): SmbEntry? {
    val name = fileName
    if (name.isNullOrEmpty() || name == "." || name == "..") return null
    return SmbEntry(
        name = name,
        isDirectory = fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L,
        size = endOfFile,
        lastModified = lastWriteTime.toEpochMillis(),
    )
}

/** 存活确认报文：会话级 ECHO 必须带当前会话 ID，否则服务端按不存在的会话拒绝。 */
internal fun smbAliveCheckRequest(dialect: SMB2Dialect, sessionId: Long): SMB2Echo =
    SMB2Echo(dialect).also { echo ->
        (echo.header as? SMB2PacketHeader)?.sessionId = sessionId
    }
