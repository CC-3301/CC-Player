package com.cc3301.ccplayer

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.Dialog
import android.app.PictureInPictureParams
import android.app.PictureInPictureUiState
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Rational
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.annotation.RequiresApi
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.cc3301.ccplayer.diagnostics.Diagnostics
import com.cc3301.ccplayer.diagnostics.DiagnosticsExporter
import com.cc3301.ccplayer.diagnostics.LastConfigurationSnapshot
import com.cc3301.ccplayer.diagnostics.configurationChangeLine
import com.cc3301.ccplayer.diagnostics.configurationChanges
import com.cc3301.ccplayer.diagnostics.configurationSnapshot
import com.cc3301.ccplayer.diagnostics.connectionLogLine
import com.cc3301.ccplayer.diagnostics.logLibraryNavigation
import com.cc3301.ccplayer.diagnostics.screenOrientationChangeLine
import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.MediaKind
import com.cc3301.ccplayer.library.MediaPreviewSource
import com.cc3301.ccplayer.library.mediaKindOf
import com.cc3301.ccplayer.network.NetworkStreams
import com.cc3301.ccplayer.network.SourceProtocol
import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.playback.OPEN_PLAYER_ACTION
import com.cc3301.ccplayer.playback.PlaybackService
import com.cc3301.ccplayer.playback.PlaybackState
import com.cc3301.ccplayer.playback.SurfaceMountRecovery
import com.cc3301.ccplayer.playback.SurfaceSession
import com.cc3301.ccplayer.playback.VideoOutputQueue
import com.cc3301.ccplayer.settings.OrientationMode
import com.cc3301.ccplayer.settings.ResumeMode
import com.cc3301.ccplayer.settings.SettingsRepository
import com.cc3301.ccplayer.ui.AppScreen
import com.cc3301.ccplayer.ui.EntryPhase
import com.cc3301.ccplayer.ui.FailedEntryExit
import com.cc3301.ccplayer.ui.HandoverAttempt
import com.cc3301.ccplayer.ui.HomeBackResult
import com.cc3301.ccplayer.ui.HomeScreen
import com.cc3301.ccplayer.ui.LibraryBackAction
import com.cc3301.ccplayer.ui.LibraryEntryAction
import com.cc3301.ccplayer.ui.LibraryScreen
import com.cc3301.ccplayer.ui.LibraryViewModel
import com.cc3301.ccplayer.ui.MediaVolumeControl
import com.cc3301.ccplayer.ui.MpvTextureView
import com.cc3301.ccplayer.ui.NavigationViewModel
import com.cc3301.ccplayer.ui.NotificationOpenAction
import com.cc3301.ccplayer.ui.PlaybackEntryOpener
import com.cc3301.ccplayer.ui.PlayerActions
import com.cc3301.ccplayer.ui.PlayerActionsAdapter
import com.cc3301.ccplayer.ui.PlayerBackAction
import com.cc3301.ccplayer.ui.PlayerDestroyTearDown
import com.cc3301.ccplayer.ui.PlayerHostMenuFacts
import com.cc3301.ccplayer.ui.PlayerLevelControls
import com.cc3301.ccplayer.ui.PlayerLoadingFacts
import com.cc3301.ccplayer.ui.PlayerScreen
import com.cc3301.ccplayer.ui.PlayerScreenAccess
import com.cc3301.ccplayer.ui.PlayerScreenViewModel
import com.cc3301.ccplayer.ui.ScreenOrientation
import com.cc3301.ccplayer.ui.SettingsScreen
import com.cc3301.ccplayer.ui.SettingsViewModel
import com.cc3301.ccplayer.ui.SourceListScreen
import com.cc3301.ccplayer.ui.browseInsetPadding
import com.cc3301.ccplayer.ui.failedEntryExit
import com.cc3301.ccplayer.ui.libraryEntryAction
import com.cc3301.ccplayer.ui.mediaFailureText
import com.cc3301.ccplayer.ui.notificationOpenAction
import com.cc3301.ccplayer.ui.pictureInPictureAspectRatio
import com.cc3301.ccplayer.ui.pictureInPictureAspectRational
import com.cc3301.ccplayer.ui.playerBackAction
import com.cc3301.ccplayer.ui.playerDestroyTearDown
import com.cc3301.ccplayer.ui.playerTopBarBackEndsPlayback
import com.cc3301.ccplayer.ui.theme.CcPlayerTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 平台 `WindowInsetsController.APPEARANCE_LOW_PROFILE_BARS` 的固定取值（SDK 未公开该常量）。 */
private const val APPEARANCE_LOW_PROFILE_BARS = 1 shl 2

/** Android 13/14 需要焦点往返来触发 Lights Out 更新；Android 15 起系统条件已放宽，不再需要。 */
private fun needsLightsOutFocusBounce(): Boolean =
    Build.VERSION.SDK_INT in Build.VERSION_CODES.TIRAMISU..Build.VERSION_CODES.UPSIDE_DOWN_CAKE

class MainActivity : ComponentActivity(), MpvTextureView.Callback {

    private val navigation: NavigationViewModel by viewModels {
        NavigationViewModel.factory(applicationContext, diagnostics)
    }

    private val library: LibraryViewModel by viewModels {
        LibraryViewModel.factory(applicationContext, navigation, diagnostics)
    }

    private val settingsViewModel: SettingsViewModel by viewModels { SettingsViewModel.factory(applicationContext) }

    /** 播放页状态持有者：收下会话事实，派生出播放页阶段。 */
    private val playerScreen: PlayerScreenViewModel by viewModels()

    /** 播放页接入口：画面载体回调与系统音量控制。 */
    private val playerAccess by lazy {
        PlayerScreenAccess(
            surfaceCallback = this,
            levelControls = PlayerLevelControls(volume = MediaVolumeControl(this)),
            onPicturePlacementFacts = { width, height, orientationPending ->
                playback?.controller?.onPicturePlacementFacts(width, height, orientationPending)
            },
        )
    }

    private val mediaPreview: MediaPreviewSource get() = (application as CcPlayerApplication).mediaPreview

    private val settings: SettingsRepository by lazy { SettingsRepository.create(applicationContext) }

    private val diagnostics get() = (application as CcPlayerApplication).diagnostics

    private val diagnosticsExporter by lazy {
        DiagnosticsExporter(
            logDirectory = File(filesDir, Diagnostics.DIRECTORY_NAME),
            outputDirectory = File(cacheDir, Diagnostics.DIRECTORY_NAME),
            systemInfo = diagnosticsSystemInfo(),
        )
    }

    /** 导出文件开头写入的版本与设备信息；取不到版本时标为未知。 */
    @Suppress("DEPRECATION")
    private fun diagnosticsSystemInfo(): List<String> {
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "未知"
        return listOf(
            "应用版本: $version",
            "设备型号: ${Build.MODEL}",
            "系统版本: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private var playback: PlaybackService.LocalBinder? = null

    /** 画面载体：屏上没有可显示画面时用它作废纹理里已收到的帧。 */
    private var videoView: MpvTextureView? = null

    /**
     * Surface 挂载恢复：三态、队列、超时、重挂与可渲染事实都归它。
     * 队列负责视频输出线程与计时，恢复策略在恢复模块里；播放核心视口由引擎在挂载时下发。
     */
    private val surfaceRecovery by lazy {
        SurfaceMountRecovery(
            queue = VideoOutputQueue(
                execute = { task ->
                    playback?.postToVideoOutput(task) ?: throw IllegalStateException("播放引擎不在")
                },
                onDiagnostic = { message -> diagnostics.log { message } },
            ),
            mount = { surface -> playback?.engine?.attachSurface(surface) ?: false },
            detachOutput = { playback?.engine?.detachSurface() },
            openOutput = { playback?.engine?.startVideoOutput() },
            // 挂载可能落在视频输出线程上：控制层的渲染可用性仍在主线程收。
            onAvailabilityChanged = { available ->
                runOnUiThread { playback?.controller?.setRenderSurfaceAvailable(available) }
            },
            onDiagnostic = { message -> diagnostics.log { message } },
        )
    }

    /** Surface 会话只报生命周期与 Surface 有效性；挂载与可渲染事实归挂载恢复。 */
    private val surfaceSession by lazy {
        SurfaceSession(
            attach = { surface ->
                if (playback != null) surfaceRecovery.attach(surface)
            },
            detach = { surfaceRecovery.detach() },
        )
    }

    /** 小窗播放中：由系统小窗状态回调驱动，界面据此隐藏叠加层。 */
    private var inPictureInPicture by mutableStateOf(false)

    /** Android 15 及以上进入小窗的动画已经开始：叠加界面在动画开始时就隐藏。 */
    private var pictureInPictureEntering by mutableStateOf(false)

    /** 设备支持画中画且应用未被系统设置禁用：不满足时不显示小窗按钮。 */
    private var pictureInPictureAvailable by mutableStateOf(true)

    /** 小窗被关闭的事实：小窗显示期间窗口被移除时记录，销毁收尾据此按退后台保活。 */
    private var pictureInPictureClosed = false

    /** 刚离开小窗模式但还没回到前台：之后直接停止或销毁说明小窗是被关闭，而不是展开成全屏。 */
    private var pictureInPictureExited = false

    /** 当前播放页的封面文件：进入小窗时按它的宽高比定窗口比例。 */
    private var playerCoverFile: File? = null

    /** 播放页宿主接线：沉浸、日志、常亮、丢弃、帧作废、方向与失败规则都在 module 内。 */
    private val hostEffects: PlayerHostEffects by lazy {
        PlayerHostEffects(
            platform = object : PlayerHostPlatform {
                override val requestedOrientation: Int
                    get() = this@MainActivity.requestedOrientation

                override fun setRequestedOrientation(orientation: Int) {
                    this@MainActivity.requestedOrientation = orientation
                }

                override fun setKeepScreenOn(keepOn: Boolean) {
                    if (keepOn) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                override fun setImmersive(immersive: Boolean) = applyImmersive(immersive)

                override fun log(message: String) = diagnostics.log { message }

                override fun discardStaleSources(): Boolean = discardByteSources()

                override fun discardCarrierFrame() {
                    videoView?.discardFrame()
                }

                override fun hideUntilNextFrame() {
                    videoView?.hideUntilNextFrame()
                }

                override fun showPlaybackFailed() = showPlaybackFailure()

                override fun closePlayer() = this@MainActivity.closePlayer()
            },
            handover = playerScreen.handover,
        )
    }

    /** 播放页是否显示：状态在播放页 ViewModel，界面重建后仍停在播放页。 */
    private var playerVisible: Boolean
        get() = playerScreen.playerVisible
        set(value) {
            playerScreen.playerVisible = value
        }

    /** 播放页视图是否常驻：离开播放页继续播放时保留视图，只隐藏；结束播放时置回 false。 */
    private var playerPageRetained: Boolean
        get() = playerScreen.playerPageRetained
        set(value) {
            playerScreen.playerPageRetained = value
        }

    /** 「APP 内后台播放」当前取值：离开播放页时决定是否停止播放。 */
    private var inAppBackgroundPlayback = SettingsRepository.DEFAULT_IN_APP_BACKGROUND_PLAYBACK

    /** 上一次记录过的屏幕方向；方向真正变化时据此写一条诊断日志。 */
    private var lastScreenOrientation = ScreenOrientation.Portrait

    /** 屏幕当前的四向方向；只在系统配置真正变化时更新，请求的方向本身不算到位。 */
    private var screenOrientation by mutableStateOf(ScreenOrientation.Portrait)

    /** 等待接手兜底的 ticker；只在前台运行，退后台即停。 */
    private var entryHandoverJob: Job? = null
    /** 沉浸切换时待执行的焦点往返；快速进出播放页时后一次取消前一次。 */
    private var immersiveBounceJob: Job? = null

    /** 最近一次下发的沉浸状态；重复下发直接忽略。 */
    private var immersiveApplied: Boolean? = null

    /** 点开媒体：视频先进入播放页，音频等媒体准备完成后进入。 */
    private val playbackEntryOpener by lazy {
        PlaybackEntryOpener(
            scope = lifecycleScope,
            handover = playerScreen.handover,
            directoryEntries = { library.directoryEntries() },
            networkStreams = { networkStreams() },
            onEnterPlayer = { enterPlayer(newSession = true) },
            onPrepared = ::onOpeningPrepared,
            onShowFailure = ::showFailure,
            onLeavePlayer = ::leaveAfterFailedEntry,
            diagnostics = diagnostics,
        )
    }

    /** 浏览页重新订阅可见项的代号：回前台时递增，让封面重试用尽的条目重新给一轮。 */
    private var libraryPreviewTick by mutableIntStateOf(0)

    /** 是否已经进过前台：第一次进入不改代号，避免刚建界面就多抽一轮。 */
    private var foregroundSeen = false

    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val binder = service as PlaybackService.LocalBinder
            playback = binder
            playbackWiring.onConnected(binder.asConnectedPlayback())
            tryConsumePendingNotificationOpen()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            playback = null
            playbackWiring.onDisconnected()
        }
    }

    /** 服务连接接线：绑定状态、字节源出口注入与设置下发、断开与退服务时的拆除。 */
    private val playbackWiring: PlaybackServiceConnection by lazy {
        PlaybackServiceConnection(
            host = object : PlaybackServiceHost {
                override val foreground: Boolean
                    get() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                override val surfaceAvailable: Boolean
                    get() = surfaceRecovery.available

                override fun startService() {
                    ContextCompat.startForegroundService(
                        this@MainActivity,
                        Intent(this@MainActivity, PlaybackService::class.java),
                    )
                }

                override fun bindService() {
                    this@MainActivity.bindService(
                        Intent(this@MainActivity, PlaybackService::class.java),
                        connection,
                        BIND_AUTO_CREATE,
                    )
                }

                override fun unbindService() {
                    this@MainActivity.unbindService(connection)
                }

                override fun stopService() {
                    this@MainActivity.stopService(Intent(this@MainActivity, PlaybackService::class.java))
                }

                override fun attachPlayerScreen() {
                    playback?.let { playerScreen.attach(it.controller) }
                }

                override fun detachPlayerScreen() {
                    playerScreen.detach()
                }

                override fun clearPlaybackReference() {
                    playback = null
                }

                override fun onEngineAvailable() {
                    surfaceSession.onEngineAvailable()
                }

                override fun resetSurfaceRecovery() {
                    surfaceRecovery.reset()
                }

                override fun attemptOpenHandover() {
                    this@MainActivity.attemptOpenHandover()
                }
            },
            scope = lifecycleScope,
            settings = PlaybackSettingsFlows(
                autoPlayNext = settings.autoPlayNext,
                resumeMode = settings.resumeMode,
                decodeMode = settings.decodeMode,
            ),
        )
    }

    /** 一次服务连接拿到的 LocalBinder 适配成接线 module 的控制器出口。 */
    private fun PlaybackService.LocalBinder.asConnectedPlayback(): ConnectedPlayback {
        val binder = this
        return object : ConnectedPlayback {
            override fun setAutoPlayNext(enabled: Boolean) = binder.controller.setAutoPlayNext(enabled)

            override fun setResumeMode(mode: ResumeMode) = binder.controller.setResumeMode(mode)

            override fun setDecodeMode(mode: DecodeMode) = binder.controller.setDecodeMode(mode)

            override fun setRenderSurfaceAvailable(available: Boolean) =
                binder.controller.setRenderSurfaceAvailable(available)

            override fun setAppInForeground(foreground: Boolean) = binder.setAppInForeground(foreground)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recordConfigurationChange(rebuilt = savedInstanceState != null, resources.configuration)
        screenOrientation = currentScreenOrientation()
        lastScreenOrientation = screenOrientation
        // 通知卡片入口先消费：冷启动时还没有播放服务连接，判定留到服务连上后再做。
        consumeOpenPlayerIntent(intent)
        lifecycleScope.launch {
            settings.inAppBackgroundPlayback.collect { inAppBackgroundPlayback = it }
        }
        // 配置变更重建：显示状态由播放页 ViewModel 保住，这里把同一个播放服务接回来；
        // Surface 先于绑定到达时由 Surface 会话补挂，不另设等待。
        // 通知卡片冷启动同样先绑定，连上后按播放会话状态决定回播放页还是留在浏览页。
        if (playerVisible || playerPageRetained || playerScreen.notificationOpenPending) playbackWiring.bind()
        // 深色界面统一用浅色系统栏图标。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            CcPlayerTheme {
                // 浏览界面顶部 inset 在这里采样一次，各界面只消费。播放页仍读实时 inset。
                val browseInsets = browseInsetPadding()
                val libraryState by library.state.collectAsState()
                val sourcesState by library.sourcesState.collectAsState()
                val settingsState by settingsViewModel.state.collectAsState()
                val navState by navigation.state.collectAsState()
                val coldStartPending by navigation.coldStartPending.collectAsState()
                val autoPlayNext by settings.autoPlayNext.collectAsState(
                    initial = SettingsRepository.DEFAULT_AUTO_PLAY_NEXT,
                )
                val orientationMode by settings.orientationMode.collectAsState(
                    initial = SettingsRepository.DEFAULT_ORIENTATION_MODE,
                )
                // 播放页宿主接线：把事实交给 module，由它按变化触发平台副作用（见 PlayerHostEffects）。
                val hostFacts = PlayerHostFacts(
                    playerVisible = playerVisible,
                    playbackState = playerScreen.playbackState,
                    picturePlacement = playerScreen.picturePlacement,
                    frameDiscards = playerScreen.frameDiscards,
                    viewportGeometrySets = playerScreen.viewportGeometrySets,
                    orientationMode = orientationMode,
                    videoAspectRatio = hostEffects.orientation.videoAspectRatio,
                    rotationOverride = hostEffects.orientation.override,
                    currentMedia = playerScreen.currentMedia,
                    targetHasVideo = playerScreen.targetHasVideo,
                    navigation = PlayerHostNavigation(
                        screen = navState.screen,
                        sourcesProtocol = navState.sourcesProtocol,
                        coldStartPending = coldStartPending,
                    ),
                )
                LaunchedEffect(hostFacts) {
                    hostEffects.sync(
                        hostFacts,
                        foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                    )
                }
                // 加载失败：提示并按入口代际决定要不要退回浏览页。
                LaunchedEffect(Unit) {
                    playerScreen.failures.collect { failure -> hostEffects.onPlaybackFailure(failure) }
                }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    if (uri != null) addRoot(uri)
                }

                // 播放页封面只给播放页里可见的纯音频目标：规则在 module，缓存读取与状态留在组合里。
                val currentMedia = playerScreen.currentMedia
                // 同一个目标进出播放页时不清空，避免封面闪一帧占位；只有换目标才清。
                var producedCoverLocation by remember { mutableStateOf<String?>(null) }
                val playerCover by produceState<File?>(
                    null,
                    currentMedia?.location,
                    currentMedia?.size,
                    currentMedia?.lastModified,
                    playerVisible,
                ) {
                    val target = playerCoverTarget(currentMedia, playerVisible, producedCoverLocation)
                        ?: return@produceState
                    if (target.clearPrevious) {
                        value = null
                        producedCoverLocation = target.media.location
                    }
                    value = mediaPreview.cachedImage(target.media)
                }
                // 封面文件给进入小窗时的窗口比例用：取最近一次组合得到的封面。
                SideEffect { playerCoverFile = playerCover }

                // 浏览界面：离开播放页继续播放时，播放页视图常驻在它下面，只隐藏、不销毁。
                val browseContent: @Composable () -> Unit = {
                    when {
                        navState.screen == AppScreen.Settings -> {
                            BackHandler { navigation.closeSettings() }
                            SettingsScreen(
                                insetPadding = browseInsets,
                                state = settingsState,
                                onSetAutoPlayNext = settingsViewModel::setAutoPlayNext,
                                onSetBackgroundPlayback = settingsViewModel::setBackgroundPlayback,
                                onSetInAppBackgroundPlayback = settingsViewModel::setInAppBackgroundPlayback,
                                onSetResumeMode = settingsViewModel::setResumeMode,
                                onSetAutoRestorePosition = settingsViewModel::setAutoRestorePosition,
                                onSetRestoreLastDirectory = settingsViewModel::setRestoreLastDirectory,
                                onSetDecodeMode = settingsViewModel::setDecodeMode,
                                onSetOrientationMode = settingsViewModel::setOrientationMode,
                                onSetDiagnosticsEnabled = settingsViewModel::setDiagnosticsEnabled,
                                onExportDiagnostics = ::exportDiagnostics,
                                onClose = navigation::closeSettings,
                            )
                        }

                        navState.screen == AppScreen.Home -> {
                            BackHandler { handleHomeBack() }
                            HomeScreen(
                                insetPadding = browseInsets,
                                onOpenProtocol = { protocol ->
                                    library.clearNetworkSourceForm()
                                    navigation.openProtocol(protocol)
                                },
                                onOpenSettings = navigation::openSettings,
                            )
                        }

                        navState.screen == AppScreen.Sources -> {
                            BackHandler {
                                library.clearNetworkSourceForm()
                                navigation.backToHome()
                            }
                            SourceListScreen(
                                insetPadding = browseInsets,
                                protocol = navState.sourcesProtocol,
                                state = sourcesState,
                                onOpenSettings = navigation::openSettings,
                                onAdd = {
                                    if (navState.sourcesProtocol == SourceProtocol.Local) {
                                        picker.launch(null)
                                    } else {
                                        library.openNewSourceForm(navState.sourcesProtocol)
                                    }
                                },
                                onOpenSource = { source ->
                                    diagnostics.log {
                                        connectionLogLine(source.protocol, source.name, source.location)
                                    }
                                    library.openSource(source)
                                },
                                onEditSource = library::openEditSourceForm,
                                onDeleteSource = library::removeSource,
                                onFormFieldChange = library::updateFormField,
                                onDismissForm = library::dismissNetworkSourceForm,
                                onSaveForm = library::saveNetworkSourceForm,
                            )
                        }

                        else -> {
                            BackHandler {
                                when (navigation.backFromLibrary()) {
                                    LibraryBackAction.NavigateUp -> library.navigateUp()
                                    LibraryBackAction.LeaveLibrary -> Unit
                                }
                            }
                            LibraryScreen(
                                insetPadding = browseInsets,
                                state = libraryState,
                                mediaPreview = mediaPreview,
                                previewReloadTick = libraryPreviewTick,
                                onOpenEntry = { entry ->
                                    logLibraryNavigation(
                                        diagnostics = diagnostics,
                                        rootName = libraryState.stack.firstOrNull()?.name ?: "",
                                        relativePath = libraryState.stack
                                            .drop(1)
                                            .joinToString("/") { it.name },
                                        entryName = entry.name,
                                        directory = entry.isDirectory,
                                    )
                                    if (entry.isDirectory) {
                                        library.enter(entry)
                                    } else {
                                        val current = playerScreen.currentMedia
                                        val reopen = libraryEntryAction(
                                            entryLocation = entry.location,
                                            currentLocation = current?.location,
                                            playbackActive = playerScreen.playbackState != PlaybackState.Idle,
                                        ) == LibraryEntryAction.ReopenPlayerPage
                                        if (reopen) {
                                            showPlayerPage()
                                        } else {
                                            val entryIsVideo = mediaKindOf(entry.name) == MediaKind.Video
                                            // 加载开始前列表与视频轨还是上一段会话的结论：首帧方向按点开的条目算。
                                            hostEffects.onEntryChosen(entryIsVideo)
                                            playbackEntryOpener.open(
                                                entry = entry,
                                                entries = libraryState.entries,
                                                enterBeforePreparing = entryIsVideo,
                                            )
                                        }
                                    }
                                },
                                onOpenSettings = navigation::openSettings,
                                onSelectView = { choice ->
                                    lifecycleScope.launch { settings.setView(choice.viewMode, choice.gridColumns) }
                                },
                                onSelectSort = { order -> lifecycleScope.launch { settings.setSortOrder(order) } },
                                onScrollToTop = library::scrollToTop,
                                onRetry = library::retry,
                                onSavePosition = library::savePosition,
                            )
                        }
                    }
                }

                when {
                    // 冷启动恢复判定完成前只显示纯色底：不画首页，也不逐级播放目录栈。
                    coldStartPending -> {
                        // 判定期间返回键忽略：不退出、不提示，也不取消本次恢复。
                        BackHandler {}
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                        )
                    }

                    // 离开播放页继续播放时播放页视图留在组合里：只隐藏、不接收触摸，Surface 不销毁；
                    // 浏览界面画在它上面。
                    playerVisible || playerPageRetained -> {
                        if (playerVisible) {
                            BackHandler { handlePlayerBack() }
                        }
                        // 会话事实只在播放页 ViewModel 构造：入口阶段来自打开交接，方向与连播按当帧取值传入。
                        val playerSession = playerScreen.session(
                            host = PlayerHostMenuFacts(
                                orientationMode = orientationMode,
                                orientationOverride = hostEffects.orientation.override,
                                screenOrientation = screenOrientation,
                                autoPlayNext = autoPlayNext,
                                pictureInPictureAvailable = pictureInPictureAvailable,
                            ),
                        )
                        val playerContent = playerScreen.content(coverFile = playerCover)
                        Box(modifier = Modifier.fillMaxSize()) {
                            PlayerScreen(
                                session = playerSession,
                                actions = playerActions,
                                content = playerContent,
                                access = playerAccess,
                                visible = playerVisible,
                                inPictureInPicture = inPictureInPicture || pictureInPictureEntering,
                            )
                            // 返回浏览界面时播放页只隐藏：整层吞掉触摸，避免浏览界面的空档落到播放页手势层。
                            if (!playerVisible) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(Unit) {
                                            awaitPointerEventScope {
                                                while (true) {
                                                    awaitPointerEvent().changes.forEach { change ->
                                                        if (change.pressed) change.consume()
                                                    }
                                                }
                                            }
                                        },
                                )
                                browseContent()
                            }
                        }
                    }

                    else -> browseContent()
                }
            }
        }
    }

    /** 通知栏媒体卡片点击：回到已有播放会话的播放页。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeOpenPlayerIntent(intent)
    }

    /** 消费通知入口：清掉动作并回写 Intent，避免界面重建时重放；判定要等播放服务连上。 */
    private fun consumeOpenPlayerIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        if (action != OPEN_PLAYER_ACTION) return
        intent.action = null
        setIntent(intent)
        playerScreen.notificationOpenPending = true
        tryConsumePendingNotificationOpen()
    }

    /**
     * 通知入口判定：冷启动时还没连上播放服务，状态要等连上后才知道，未连上时留着待消费。
     * 已有会话回到播放页；小窗显示时回到全屏并退出小窗；没有会话或已在全屏则不处理。
     */
    private fun tryConsumePendingNotificationOpen() {
        if (!playerScreen.notificationOpenPending) return
        val state = playback?.controller?.state?.value ?: return
        playerScreen.notificationOpenPending = false
        when (
            notificationOpenAction(
                action = OPEN_PLAYER_ACTION,
                playbackState = state,
                playerVisible = playerVisible,
                inPictureInPicture = isInPictureInPictureMode,
            )
        ) {
            NotificationOpenAction.ShowPlayerPage -> showPlayerPage()
            NotificationOpenAction.ExitPictureInPicture -> exitPictureInPictureToFullscreen()
            NotificationOpenAction.Ignore -> Unit
        }
    }

    /** 结束小窗回到全屏窗口：点通知卡片与播放页退出时都用它把任务带回前台全屏。 */
    private fun exitPictureInPictureToFullscreen() {
        if (!isInPictureInPictureMode) return
        // 任务已被带到前台但系统仍留在小窗时，补一次自拉起让系统展开到全屏。
        runCatching {
            startActivity(
                Intent(this@MainActivity, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
            )
        }
    }

    /** 首页返回：第一次提示，2 秒内再按才退出。 */
    private fun handleHomeBack() {
        when (navigation.onHomeBack()) {
            HomeBackResult.ShowExitHint ->
                Toast.makeText(this, getString(R.string.app_exit_hint), Toast.LENGTH_SHORT).show()

            HomeBackResult.Exit -> finish()
        }
    }

    /** 播放页动作：宿主在这一处接入播放控制层与自身动作，界面只调动作接口。 */
    private val playerActions: PlayerActions by lazy {
        PlayerActionsAdapter(
            controller = { playback?.controller },
            progress = { playerScreen.progress },
            onDiagnostic = { message -> diagnostics.log { message } },
            onSelectOrientationMode = ::selectOrientationMode,
            onToggleAutoPlayNext = ::toggleAutoPlayNext,
            onToggleRotation = ::toggleRotation,
            onEnterPictureInPicture = ::enterPictureInPicture,
            onBack = ::handlePlayerTopBarBack,
        )
    }

    /** 方向设置：清掉本次转屏结果并写回设置。 */
    private fun selectOrientationMode(mode: OrientationMode) {
        hostEffects.clearOrientationOverride()
        lifecycleScope.launch { settings.setOrientationMode(mode) }
    }

    private fun toggleAutoPlayNext() {
        lifecycleScope.launch { settings.setAutoPlayNext(!settings.autoPlayNext.first()) }
    }

    /** 转屏：只影响本次播放，不改设置。 */
    private fun toggleRotation() {
        hostEffects.toggleRotation(currentScreenOrientation())
    }

    /** 汇总轮转日志为一个纯文本文件，交给系统分享面板。 */
    private fun exportDiagnostics() {
        lifecycleScope.launch {
            val exported = withContext(Dispatchers.IO) {
                try {
                    Result.success(diagnosticsExporter.export())
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
            }
            if (exported.isFailure) {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.settings_export_failed),
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }
            val file = exported.getOrNull()
            if (file == null) {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.settings_export_empty),
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }
            val uri = runCatching {
                FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
            }.getOrNull()
            if (uri == null) {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.settings_export_failed),
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, getString(R.string.settings_export_diagnostics)))
        }
    }

    /** 取持久读授权：目录选定后重启仍可读，不需要任何存储权限。 */
    private fun addRoot(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        library.addLocalRoot(uri.toString())
    }

    /**
     * 进入播放页。入口阶段由播放页 ViewModel 里的打开交接在打开时先行建立，这里只负责界面与会话。
     *
     * [newSession] 为真表示开始新的播放会话（从浏览页点进来），比例与转屏结果作废；
     * 为假表示回到同一会话（通知栏入口等），沿用已记录的比例。
     */
    private fun enterPlayer(newSession: Boolean) {
        if (newSession) {
            // 新的打开开始时先收掉上一次的接手兜底 ticker；等待接手由打开交接重新起算。
            stopEntryHandoverTimer()
            hostEffects.beginPlayback()
            // 打开另一个目标：旧片立即停止出声、屏上旧画面撤掉，方向与比例按新目标判定。
            playback?.controller?.beginOpenHandover()
        } else {
            hostEffects.clearOrientationOverride()
        }
        playerVisible = true
        playback?.let { playerScreen.attach(it.controller) }
        updateKeepScreenOn()
        requestNotificationPermission()
        playbackWiring.startAndBind()
    }

    /** 起播前连不上时用提示条告知。 */
    private fun showFailure(failure: MediaFailure) {
        Toast.makeText(this, getString(mediaFailureText(failure)), Toast.LENGTH_LONG).show()
    }

    /** 播放失败用既有文案提示；接手兜底超时与入口目标不在列表都走这一条。 */
    private fun showPlaybackFailure() {
        Toast.makeText(this, getString(R.string.player_playback_failed), Toast.LENGTH_SHORT).show()
    }

    /** 回环代理按播放会话建立：由播放服务持有并随服务销毁关闭，不随播放页销毁释放。 */
    private fun networkStreams(): NetworkStreams =
        (application as CcPlayerApplication).playbackSources.streams()

    /** 准备完成：加载即将开始，起表等接手，并在播放服务与画面就绪时立刻尝试一次。 */
    private fun onOpeningPrepared() {
        // 加载开始：目标的视频轨以加载结果为准，不再用点开时的扩展名事实。
        hostEffects.onOpeningPrepared()
        startEntryHandoverTimer()
        attemptOpenHandover()
    }

    /** 起播交给播放控制层：返回是否接受这次打开；接受后重新上报一次当前前后台。 */
    private fun startOpeningPlayback(
        files: List<MediaFile>,
        current: MediaFile,
        generation: Int,
        directoryEntries: List<MediaFile>,
    ): Boolean {
        val accepted = playback?.controller?.openPlaylist(files, current, generation, directoryEntries) == true
        // 播放可能在退后台之后才真正开始，开播后重新上报一次当前前后台。
        if (accepted) playbackWiring.setAppInForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        return accepted
    }

    /** 尝试接手：接手标记与起播在同一个调用里完成，界面只按结论收尾。 */
    private fun attemptOpenHandover() {
        if (playback == null) return
        when (
            playerScreen.handover.attemptHandover(
                canStart = surfaceSession.hasSurface,
                startPlayback = ::startOpeningPlayback,
            )
        ) {
            HandoverAttempt.Accepted -> stopEntryHandoverTimer()
            HandoverAttempt.Rejected -> {
                // 目标不在列表：按失败收尾并给出播放失败提示，不静默返回。
                showPlaybackFailure()
                leaveAfterFailedEntry()
            }
            HandoverAttempt.NotYet -> Unit
        }
    }

    /** 等待接手的兜底 ticker：时间由这里推进，到点由打开交接给出结论。 */
    private fun startEntryHandoverTimer() {
        if (entryHandoverJob != null) return
        if (!playerScreen.handover.isAwaitingHandover) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        entryHandoverJob = lifecycleScope.launch {
            try {
                while (isActive) {
                    delay(ENTRY_HANDOVER_TICK_MILLIS)
                    if (!playerScreen.handover.advance()) continue
                    // 兜底到点用播放失败的既有文案提示，再按现有会话回滚。
                    showPlaybackFailure()
                    diagnostics.log { "打开交接超时: 播放控制层未接手" }
                    leaveAfterFailedEntry()
                    break
                }
            } finally {
                val runningJob = coroutineContext[Job]
                if (entryHandoverJob === runningJob) entryHandoverJob = null
            }
        }
    }

    /** 停表：接手、失败、退后台与离开播放页都调用。 */
    private fun stopEntryHandoverTimer() {
        entryHandoverJob?.cancel()
        entryHandoverJob = null
    }

    /** 通知栏要能显示就得有这个权限（Android 13 起）。 */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** 退到后台：不拆挂画面，屏幕停住的最后一帧原样保留。是否暂停由播放服务按后台播放设置决定。 */
    override fun onStop() {
        // 小窗显示期间窗口被移除（关闭小窗）会走到停止：记下这一事实，销毁收尾据此按退后台保活。
        if (inPictureInPicture || isInPictureInPictureMode || pictureInPictureExited) {
            pictureInPictureClosed = true
        }
        super.onStop()
        // 退后台停止接手兜底的 ticker：暂停期间不计入前台等待。
        stopEntryHandoverTimer()
        playerScreen.handover.onForegroundChanged(false)
        diagnostics.log("应用退到后台")
        val binder = playback
        // 窗口不可见不拆挂：Surface 由应用进程持有，视频输出与窗口句柄都保持原样。
        if (binder != null && surfaceSession.hasSurface) diagnostics.log("窗口不可见但 Surface 存活，未重建视频输出")
        playbackWiring.setAppInForeground(false)
        // 退后台立即释放常亮，不等播放状态回调。
        updateKeepScreenOn()
        // 退后台时手势不会再收尾：落定预览并恢复声音，后台播放开着也一样。
        binder?.controller?.commitSeekPreview()
        // 后台且（后台播放关闭或已暂停）时才丢，地址不变，只打陈旧标记；
        // 加载中不能丢：当前响应正踩在这些源上，先记待丢弃，加载结束或回前台前补做。
        if (binder != null) {
            hostEffects.onLeftForeground(
                backgroundPlaybackOff = binder.blocksBackgroundPlayback,
                state = binder.controller.state.value,
            )
        }
    }

    /**
     * 丢弃已建立的字节源：只打陈旧标记，不取锁也不碰 I/O，当场做完——
     * 回前台后的第一条请求一定读到标记，不会先用旧源读一段再重建。
     * 返回是否真的丢了；还没有流时返回 false，待丢弃标志留着等下一次补做。
     */
    private fun discardByteSources(): Boolean =
        (application as CcPlayerApplication).playbackSources.discardByteSources()


    override fun onResume() {
        super.onResume()
        // 界面回到前台（含小窗展开回全屏）：此前的小窗退出不再算关闭小窗。
        pictureInPictureExited = false
        pictureInPictureClosed = false
    }

    override fun onStart() {
        super.onStart()
        // 系统设置里禁用或重新启用本应用画中画后返回只走 onStart：每次回到前台重算一次可用性。
        pictureInPictureAvailable = pictureInPictureAvailableOnDevice()
        diagnostics.log("应用进入前台")
        playbackWiring.setAppInForeground(true)
        updateKeepScreenOn()
        // 退后台时因加载中没丢成的字节源，回前台先补做、再让播放核心发起请求。
        hostEffects.onReturnedToForeground()
        // 回前台让浏览页重新订阅可见项：封面重试用尽（含 SMB 会话作废）的条目重新给一轮。
        if (foregroundSeen) libraryPreviewTick++
        foregroundSeen = true
        // 回前台继续等待接手的兜底计时；退后台期间已停表。
        playerScreen.handover.onForegroundChanged(true)
        startEntryHandoverTimer()
    }

    /** 仅前台且播放页在场、播放或加载时保持屏幕常亮；暂停、片尾、离开播放页与退后台立即释放。 */
    private fun updateKeepScreenOn(state: PlaybackState = playerScreen.playbackState) {
        hostEffects.updateKeepScreenOn(
            foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
            playerVisible = playerVisible,
            state = state,
        )
    }

    override fun onSurfaceReady(surface: Surface) {
        surfaceSession.onSurfaceCreated(surface)
        attemptOpenHandover()
    }

    override fun onViewAttached(view: MpvTextureView) {
        videoView = view
    }

    /**
     * 画面载体产出「画面已就位」：带上视图当前的布局宽高转给播放控制层，作为撤黑判据。
     */
    override fun onPicturePresented(laidOutWidth: Int, laidOutHeight: Int) {
        playback?.controller?.onPicturePresented(laidOutWidth, laidOutHeight)
    }

    /** 播放页加载事实：入口事实与控制层事实合到一处，返回与顶栏共用。 */
    private fun playerLoadingFacts(
        playbackState: PlaybackState = playerScreen.playbackState,
        switching: Boolean = playerScreen.switching,
        restoring: Boolean = playerScreen.restoring,
    ): PlayerLoadingFacts = playerScreen.loading(
        playbackState = playbackState,
        switching = switching,
        restoring = restoring,
    )

    /**
     * 播放页系统返回：切集只取消这一跳；首次加载、恢复原片与错误态退出播放页；
     * 其余播放状态按「APP 内后台播放」决定离开后是否继续播放。
     */
    private fun handlePlayerBack() {
        val state = playerScreen.playbackState
        when (
            playerBackAction(
                loading = playerLoadingFacts(),
                playbackState = state,
                failed = playerScreen.playbackFailed,
                inAppBackgroundPlayback = inAppBackgroundPlayback,
                atEpisodeEnd = playback?.controller?.atEpisodeEnd == true,
            )
        ) {
            PlayerBackAction.CancelOpening -> leavePlayerPage()
            PlayerBackAction.CancelSwitch -> cancelSwitchOrReevaluate()
            PlayerBackAction.StopAndLeave -> closePlayer()
            PlayerBackAction.LeaveAndContinue -> leavePlayerPage()
        }
    }

    /** 顶栏返回：打开尚未接手时与系统返回走同一套判定；其余阶段左上角返回总是结束播放。 */
    private fun handlePlayerTopBarBack() {
        if (playerTopBarBackEndsPlayback(playerLoadingFacts())) {
            closePlayer()
        } else {
            handlePlayerBack()
        }
    }

    /**
     * 取消切集；返回前切集已经结束时按控制层最新状态重新判定一次。
     * 竞态下不因取消失败直接停播；仅当播放会话不存在或最新状态要求退出时才关闭播放页。
     */
    private fun cancelSwitchOrReevaluate() {
        val binder = playback ?: run {
            closePlayer()
            return
        }
        if (binder.controller.cancelSwitch()) return
        val state = binder.controller.state.value
        val switching = binder.controller.switching.value
        when (
            playerBackAction(
                loading = playerLoadingFacts(
                    playbackState = state,
                    switching = switching,
                    restoring = binder.controller.restoring.value,
                ),
                playbackState = state,
                failed = binder.controller.playbackFailed.value,
                inAppBackgroundPlayback = inAppBackgroundPlayback,
                atEpisodeEnd = binder.controller.atEpisodeEnd,
            )
        ) {
            PlayerBackAction.CancelOpening -> leavePlayerPage()
            PlayerBackAction.CancelSwitch -> Unit
            PlayerBackAction.StopAndLeave -> closePlayer()
            PlayerBackAction.LeaveAndContinue -> leavePlayerPage()
        }
    }

    /**
     * 离开播放页但保持播放：播放列表、当前项与进度留在播放服务里，
     * 播放页视图常驻不销毁，返回播放页时直接沿用，不重新解析目录或加载文件。
     */
    private fun leavePlayerPage() {
        stopEntryHandoverTimer()
        playbackEntryOpener.cancel()
        // 打开没有真正开始就离开：撤回交接，旧片恢复出声与画面。
        playback?.controller?.cancelOpenHandover()
        // 继续播放：视频轨与 Surface 都留在组合里，视图只隐藏，视频输出不拆。
        playerScreen.handover.onLeftPlayerPage()
        playerPageRetained = true
        playerVisible = false
        restoreBrowserSystemUi()
        updateKeepScreenOn()
    }

    /** 入口失败收尾：有旧会话且不在片尾时只离开播放页；没有会话或旧会话停在片尾则结束播放。 */
    private fun leaveAfterFailedEntry() {
        val controller = playback?.controller
        val state = controller?.state?.value
        when (failedEntryExit(state, controller?.atEpisodeEnd == true)) {
            FailedEntryExit.LeavePlayerPage -> leavePlayerPage()
            FailedEntryExit.StopPlayback -> closePlayer()
        }
    }

    /** 回到播放页：沿用播放服务里的会话，不重建播放，也不重新加载文件。 */
    private fun showPlayerPage() {
        if (playerVisible) return
        val binder = playback ?: return
        if (binder.controller.state.value == PlaybackState.Idle) return
        enterPlayer(newSession = false)
    }

    override fun onSurfaceReleased() {
        // 只有 Surface 真正销毁才分离：窗口不可见不触发这个回调。
        surfaceSession.onSurfaceDestroyed()
    }

    private fun closePlayer() {
        stopEntryHandoverTimer()
        playbackEntryOpener.cancel()
        playback?.controller?.stop()
        playerScreen.handover.onLeftPlayerPage()
        // 结束播放：播放页视图退出组合，视频输出随播放服务停止销毁。
        playerPageRetained = false
        playerVisible = false
        playerScreen.detach()
        // 切回浏览页前恢复系统栏与方向，避免 insets 变化让浏览页布局跳动。
        restoreBrowserSystemUi()
        updateKeepScreenOn()
        playbackWiring.stop()
        (application as CcPlayerApplication).closePlaybackSources()
    }

    /**
     * 退出播放页：恢复系统栏与方向，保证它们在页面切换前到位。
     *
     * 覆盖清零、比例保留到下一次回到同一会话；上一段会话的视频轨结论作废，避免新会话首帧被它带偏。
     * 方向由 [PlayerHostEffects.restoreBrowserChrome] 交回系统，重复调用无副作用。
     */
    private fun restoreBrowserSystemUi() {
        // 不在播放页：系统栏与方向交回系统；比例留到下一次回到同一会话。
        hostEffects.restoreBrowserChrome()
        // 播放页退出时仍在小窗：显式离开小窗回到正常界面，不把浏览页留在小窗里。
        exitPictureInPictureToFullscreen()
    }

    /** 当前屏幕的四向方向，供转屏按钮从现状切换与方向日志判定。 */
    private fun currentScreenOrientation(): ScreenOrientation =
        when (displayRotation()) {
            Surface.ROTATION_90 -> ScreenOrientation.Landscape
            Surface.ROTATION_180 -> ScreenOrientation.ReversePortrait
            Surface.ROTATION_270 -> ScreenOrientation.ReverseLandscape
            else -> ScreenOrientation.Portrait
        }

    /** 显示旋转值；180° 反向与正向同属一个族，只能由它区分。 */
    private fun displayRotation(): Int =
        getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
            ?: Surface.ROTATION_0

    /**
     * 每次方向真正切换都写一条日志。
     *
     * 部分机型在这个回调里读到的显示方向仍是旧值：播放页的方向等待因此等不到对齐，
     * 由 2 秒上限兜底，多黑 2 秒后照常出画面。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        recordConfigurationChange(rebuilt = false, newConfig)
        screenOrientation = currentScreenOrientation()
        recordScreenOrientation(screenOrientation)
    }

    /** 记录一次屏幕方向切换；同一方向不重复记录。 */
    private fun recordScreenOrientation(orientation: ScreenOrientation) {
        if (orientation == lastScreenOrientation) return
        val previous = lastScreenOrientation
        lastScreenOrientation = orientation
        diagnostics.log {
            screenOrientationChangeLine(
                from = screenOrientationLabel(previous),
                to = screenOrientationLabel(orientation),
            )
        }
    }

    /**
     * 记录界面创建或系统配置变化：界面重建时带上是哪几项配置变了。
     * 快照跟随进程，进程重启后没有上一次快照，不比较。
     */
    private fun recordConfigurationChange(rebuilt: Boolean, config: Configuration) {
        val previous = LastConfigurationSnapshot.value
        val current = configurationSnapshot(config)
        LastConfigurationSnapshot.value = current
        diagnostics.log {
            configurationChangeLine(rebuilt = rebuilt, changes = configurationChanges(previous, current))
        }
    }

    /**
     * 屏幕方向在诊断日志里的文案：按四个方向分别记录。[ScreenOrientation.System] 不写方向日志，
     * 该分支只为枚举完整。
     */
    private fun screenOrientationLabel(orientation: ScreenOrientation): String = when (orientation) {
        ScreenOrientation.Portrait -> "竖屏"
        ScreenOrientation.ReversePortrait -> "反向竖屏"
        ScreenOrientation.Landscape -> "横屏"
        ScreenOrientation.ReverseLandscape -> "反向横屏"
        ScreenOrientation.System -> "系统"
    }

    private fun applyImmersive(immersive: Boolean) {
        if (immersive == immersiveApplied) return
        val wasImmersive = immersiveApplied
        immersiveApplied = immersive
        immersiveBounceJob?.cancel()
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            setLowProfileSystemBars(true)
            if (needsLightsOutFocusBounce() && window.decorView.hasWindowFocus()) {
                immersiveBounceJob = lifecycleScope.launch {
                    delay(100)
                    showFocusBounceDialog()
                }
            }
        } else if (wasImmersive == true && needsLightsOutFocusBounce() && window.decorView.hasWindowFocus()) {
            immersiveBounceJob = lifecycleScope.launch {
                showFocusBounceDialog {
                    setLowProfileSystemBars(false)
                    controller.show(WindowInsetsCompat.Type.systemBars())
                    delay(60)
                }
            }
        } else {
            setLowProfileSystemBars(false)
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * 系统栏的低调外观：播放页沉浸期间设置，退出时清除。
     * 系统只在「全屏状态变化且系统栏外观变化」时把指针空闲隐藏切到 3 秒档；
     * 书库、浏览页、设置页不设置，保持系统默认档位。
     */
    @SuppressLint("WrongConstant")
    private fun setLowProfileSystemBars(lowProfile: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = APPEARANCE_LOW_PROFILE_BARS
            window.insetsController?.setSystemBarsAppearance(if (lowProfile) mask else 0, mask)
        } else {
            @Suppress("DEPRECATION")
            val flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (lowProfile) {
                flags or View.SYSTEM_UI_FLAG_LOW_PROFILE
            } else {
                flags and View.SYSTEM_UI_FLAG_LOW_PROFILE.inv()
            }
        }
    }

    /**
     * 1×1 透明、不可触摸、不变暗的焦点窗口：制造一次瞬时焦点往返，让系统重新比较当前指针档位；
     * [whileFocused] 在对话框持有焦点期间执行（退出播放页时用它在焦点离开播放窗口时恢复系统栏与外观）。
     */
    private suspend fun showFocusBounceDialog(whileFocused: suspend () -> Unit = {}) {
        val dialog = Dialog(this, android.R.style.Theme_Translucent_NoTitleBar).apply {
            setCancelable(false)
            window?.apply {
                setDimAmount(0f)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                setBackgroundDrawable(android.graphics.Color.TRANSPARENT.toDrawable())
                setLayout(1, 1)
            }
        }
        try {
            dialog.show()
            delay(60)
            whileFocused()
        } finally {
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        applyPictureInPictureMode(isInPictureInPictureMode)
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onPictureInPictureUiStateChanged(pictureInPictureUiState: PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pictureInPictureUiState)
        // Android 15 及以上在进入动画一开始就隐藏叠加界面。
        pictureInPictureEntering = pictureInPictureUiState.isTransitioningToPip
    }

    /**
     * 进出小窗的状态切换：进入退出沉浸全屏并释放常亮，回全屏恢复沉浸与常亮；
     * 方向不下发、视口不重建，面板与手势提示由播放页按小窗状态收起与恢复。
     */
    private fun applyPictureInPictureMode(isInPictureInPictureMode: Boolean) {
        if (isInPictureInPictureMode == inPictureInPicture) return
        inPictureInPicture = isInPictureInPictureMode
        if (!isInPictureInPictureMode) pictureInPictureEntering = false
        // 离开小窗后到前台恢复之前先记着：这段期间停止或销毁说明小窗是被关闭而不是展开。
        pictureInPictureExited = !isInPictureInPictureMode
        hostEffects.setPictureInPicture(isInPictureInPictureMode)
        updateKeepScreenOn()
    }

    /**
     * 进入小窗播放：窗口比例优先画面帧/目标比例，其次缓存封面宽高比，再退 1:1；
     * 过渡提示取画面视图的窗口坐标；不设自定义操作，播放控制由现有 MediaSession 提供。
     * 进入失败静默留在全屏。
     */
    private fun enterPictureInPicture() {
        if (isInPictureInPictureMode || !pictureInPictureAvailable) return
        val coverSize = playerCoverSize()
        val ratio = pictureInPictureAspectRatio(
            frameAspectRatio = playerScreen.picturePlacement.aspectRatio,
            coverWidth = coverSize?.first,
            coverHeight = coverSize?.second,
        )
        val (width, height) = pictureInPictureAspectRational(ratio)
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(width, height))
            .apply { pictureSourceRectHint()?.let(::setSourceRectHint) }
            .build()
        runCatching { enterPictureInPictureMode(params) }
    }

    /** 缓存封面图的原始宽高：只读图片头，取不到时返回 null。 */
    private fun playerCoverSize(): Pair<Int, Int>? {
        val file = playerCoverFile ?: return null
        val bounds = runCatching {
            BitmapFactory.Options().also { options ->
                options.inJustDecodeBounds = true
                BitmapFactory.decodeFile(file.absolutePath, options)
            }
        }.getOrNull() ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return bounds.outWidth to bounds.outHeight
    }

    /** 画面视图在当前窗口里的坐标，作为进出小窗的过渡提示。 */
    private fun pictureSourceRectHint(): Rect? {
        val view = videoView ?: return null
        if (view.width <= 0 || view.height <= 0 || !view.isAttachedToWindow) return null
        val location = IntArray(2)
        view.getLocationInWindow(location)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    /** 设备支持画中画且本应用未被系统设置禁用：不满足时不显示小窗按钮。 */
    private fun pictureInPictureAvailableOnDevice(): Boolean {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        val appOps = getSystemService(AppOpsManager::class.java) ?: return true
        return appOps.checkOpNoThrow(
            AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
            android.os.Process.myUid(),
            packageName,
        ) != AppOpsManager.MODE_ERRORED
    }

    override fun onDestroy() {
        if (isFinishing) diagnostics.logSync("应用退出")
        surfaceSession.release()
        surfaceRecovery.release()
        when (
            playerDestroyTearDown(
                changingConfigurations = isChangingConfigurations,
                closedFromPictureInPicture = pictureInPictureClosed || inPictureInPicture || isInPictureInPictureMode,
            )
        ) {
            PlayerDestroyTearDown.KeepForConfigurationChange -> {
                // 配置变更重建：只解绑连接，播放服务、播放核心与正在读的网络流都不结束，由新界面接回。
                // 准备中的打开没有可接回的运行体：准备协程随旧界面取消，这里按撤回退出播放页。
                if (playerScreen.handover.phase == EntryPhase.Preparing) leaveAfterFailedEntry()
                playbackWiring.unbind()
            }
            PlayerDestroyTearDown.KeepBackgroundPlayback -> {
                // 关闭小窗：系统结束播放页，视同退到后台；播放服务、播放核心与网络字节源保活，只解绑界面。
                stopEntryHandoverTimer()
                playbackEntryOpener.cancel()
                playerScreen.handover.onLeftPlayerPage()
                playerScreen.detach()
                playbackWiring.unbind()
            }
            PlayerDestroyTearDown.StopPlayback -> {
                playbackWiring.stop()
                (application as CcPlayerApplication).closePlaybackSources()
            }
        }
        super.onDestroy()
    }

    private companion object {
        /** 等待接手兜底的推进间隔。 */
        const val ENTRY_HANDOVER_TICK_MILLIS = 250L
    }
}
