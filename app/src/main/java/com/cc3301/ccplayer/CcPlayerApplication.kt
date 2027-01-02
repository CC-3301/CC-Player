package com.cc3301.ccplayer

import android.app.Application
import android.os.SystemClock
import com.cc3301.ccplayer.diagnostics.CrashLogger
import com.cc3301.ccplayer.diagnostics.Diagnostics
import com.cc3301.ccplayer.diagnostics.SessionFileSink
import com.cc3301.ccplayer.library.CachedMediaPreviewSource
import com.cc3301.ccplayer.library.MediaPreviewHolder
import com.cc3301.ccplayer.library.MediaPreviewSource
import com.cc3301.ccplayer.library.SafMediaFileTree
import com.cc3301.ccplayer.network.DataStoreBookmarkStore
import com.cc3301.ccplayer.network.EncryptedCredentialStore
import com.cc3301.ccplayer.network.MediaSources
import com.cc3301.ccplayer.network.PlaybackSourceSession
import com.cc3301.ccplayer.network.NetworkProtocol
import com.cc3301.ccplayer.network.NetworkSourceRepository
import com.cc3301.ccplayer.network.ProtocolSources
import com.cc3301.ccplayer.playback.SubtitleFonts
import com.cc3301.ccplayer.playback.SystemCoverRequests
import com.cc3301.ccplayer.settings.SettingsRepository
import com.cc3301.ccplayer.smb.SmbJConnector
import com.cc3301.ccplayer.smb.SmbLocation
import com.cc3301.ccplayer.smb.SmbLocator
import com.cc3301.ccplayer.smb.SmbMediaFileTree
import com.cc3301.ccplayer.smb.SmbMediaReads
import com.cc3301.ccplayer.smb.SmbSessions
import com.cc3301.ccplayer.smb.SmbSourceVerifier
import com.cc3301.ccplayer.smb.SmbStreams
import com.cc3301.ccplayer.webdav.OkHttpWebDavTransport
import com.cc3301.ccplayer.webdav.WebDavAddress
import com.cc3301.ccplayer.webdav.WebDavLocator
import com.cc3301.ccplayer.webdav.WebDavMediaFileTree
import com.cc3301.ccplayer.webdav.WebDavMediaReads
import com.cc3301.ccplayer.webdav.WebDavSourceVerifier
import com.cc3301.ccplayer.webdav.WebDavStreams
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** 应用进程：持有诊断日志、媒体来源装配与进程内唯一的预览源，并把 Java 未捕获异常写进日志后交回默认处理器。 */
class CcPlayerApplication : Application() {

    lateinit var diagnostics: Diagnostics
        private set

    /** 字幕字体：进程启动时在后台释放，播放核心初始化前保证就绪。 */
    val subtitleFonts: SubtitleFonts by lazy { SubtitleFonts(this, diagnostics) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** 系统媒体封面生成：任务与补发计数跟随进程，播放服务重建后仍然有效。 */
    internal val systemCovers: SystemCoverRequests by lazy {
        SystemCoverRequests(start = { task -> scope.launch { task() } })
    }

    private val settings: SettingsRepository by lazy { SettingsRepository.create(this) }

    /** 连接源仓库：目录、封面、播放与地址校验共用一份。 */
    val sourceRepository: NetworkSourceRepository by lazy {
        NetworkSourceRepository(
            store = DataStoreBookmarkStore.create(this),
            credentials = EncryptedCredentialStore.create(this),
        )
    }

    private val smbConnector by lazy { SmbJConnector(diagnostics = diagnostics) }

    /** 应用级 SMB 会话：目录浏览、封面与播放共用，闲置回收由会话层负责。 */
    val smbSessions: SmbSessions by lazy {
        SmbSessions(smbConnector, diagnostics = diagnostics)
    }

    /** 媒体来源装配：本地与各网络协议各一项，整个进程只有这一份。 */
    val mediaSources: MediaSources by lazy { createMediaSources() }

    /** 本次播放会话的网络字节源出口：不随播放页销毁释放，随播放服务销毁关闭。 */
    val playbackSources = PlaybackSourceSession { mediaSources.playbackStreams() }

    /**
     * 关闭本次播放会话的网络字节源：关闭要发协议层关闭请求，死会话最坏吃满单次请求上限。
     * 退出应用时界面已不可靠，用独立线程保证关完。
     */
    fun closePlaybackSources() {
        val streams = playbackSources.close() ?: return
        thread(isDaemon = true, name = "network-streams-close") {
            val startedAt = SystemClock.elapsedRealtime()
            val failure = runCatching { streams.close() }.exceptionOrNull()
            val elapsedMillis = SystemClock.elapsedRealtime() - startedAt
            // 尽力关：进程先死就交给系统断链，这里只留耗时与失败原因。
            diagnostics.log {
                if (failure == null) {
                    "关闭网络流完成: $elapsedMillis ms"
                } else {
                    "关闭网络流失败: $elapsedMillis ms (${failure::class.java.simpleName}: ${failure.message})"
                }
            }
        }
    }

    private val previewHolder = MediaPreviewHolder {
        // 后台范围用进程级 scope：时长补读等任务跟随应用，不随界面重建。
        CachedMediaPreviewSource.create(this, mediaSources, diagnostics, backgroundScope = scope)
    }

    /** 缩略图预览源：整个进程只有一份，转屏与界面重建后复用同一个抽帧许可。 */
    val mediaPreview: MediaPreviewSource get() = previewHolder.instance

    /**
     * 每个协议一项：目录、预览读、播放打开器与地址校验在这里捆一次，回环代理按播放会话另建。
     * WebDAV 的四个接缝共用同一个 OkHttp 传输，连接池只有一份。
     */
    private fun createMediaSources(): MediaSources {
        val smbLocator = SmbLocator(sourceRepository)
        val webDavTransport = OkHttpWebDavTransport()
        val webDavLocator = WebDavLocator(sourceRepository)
        return MediaSources(
            localTree = SafMediaFileTree(this),
            protocols = mapOf(
                NetworkProtocol.Smb to ProtocolSources(
                    tree = SmbMediaFileTree(smbSessions, smbLocator),
                    reads = SmbMediaReads(smbSessions, smbLocator),
                    verifier = SmbSourceVerifier(smbConnector),
                    openPlayback = { _ -> SmbStreams(smbSessions, smbLocator) },
                ),
                NetworkProtocol.WebDav to ProtocolSources(
                    tree = WebDavMediaFileTree(webDavTransport, webDavLocator),
                    reads = WebDavMediaReads(webDavTransport, webDavLocator),
                    verifier = WebDavSourceVerifier(webDavTransport),
                    openPlayback = { server -> WebDavStreams(webDavTransport, webDavLocator, server) },
                ),
            ),
            schemes = mapOf(
                SmbLocation.SCHEME to NetworkProtocol.Smb,
                WebDavAddress.SCHEME_HTTP to NetworkProtocol.WebDav,
                WebDavAddress.SCHEME_HTTPS to NetworkProtocol.WebDav,
            ),
            diagnostics = diagnostics,
        )
    }

    override fun onCreate() {
        super.onCreate()
        diagnostics = Diagnostics(SessionFileSink(File(filesDir, Diagnostics.DIRECTORY_NAME)))
        installCrashHandler()
        // 字体释放要早于 mpv 初始化，放到后台线程做，播放核心初始化时通常已经就绪。
        scope.launch(Dispatchers.IO) { subtitleFonts.prepare() }
        scope.launch {
            var initialized = false
            var backoffMillis = INITIAL_RETRY_DELAY_MILLIS
            while (isActive) {
                try {
                    settings.diagnosticsEnabled
                        .distinctUntilChanged()
                        .collect { enabled ->
                            backoffMillis = INITIAL_RETRY_DELAY_MILLIS
                            diagnostics.enabled = enabled
                            if (!initialized) {
                                initialized = true
                                if (enabled) diagnostics.logSync("应用启动")
                            } else if (enabled) {
                                diagnostics.logSync("诊断日志已开启")
                            }
                        }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // 读失败时按默认关闭处理，退避后重新采集。
                    diagnostics.enabled = false
                    delay(backoffMillis)
                    backoffMillis = (backoffMillis * 2).coerceAtMost(MAX_RETRY_DELAY_MILLIS)
                }
            }
        }
    }

    /**
     * 崩溃路径同步读取开关，避免启动后立即崩溃时开关还没读到。
     * 读取设置可能卡住，超时回退到内存中的标志；日志失败也由 [CrashLogger] 兜底委托。
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val crashLogger = CrashLogger(
            isEnabled = {
                runBlocking {
                    withTimeoutOrNull(CRASH_SETTING_TIMEOUT_MILLIS) {
                        settings.diagnosticsEnabled.first()
                    }
                } ?: diagnostics.enabled
            },
            write = diagnostics::logCrash,
        )
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            crashLogger.handle(thread, throwable, previous)
        }
    }

    private companion object {
        const val CRASH_SETTING_TIMEOUT_MILLIS = 500L
        const val INITIAL_RETRY_DELAY_MILLIS = 1_000L
        const val MAX_RETRY_DELAY_MILLIS = 30_000L
    }
}
