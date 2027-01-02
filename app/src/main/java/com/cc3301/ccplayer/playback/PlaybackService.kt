package com.cc3301.ccplayer.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.media.app.NotificationCompat.MediaStyle
import com.cc3301.ccplayer.CcPlayerApplication
import com.cc3301.ccplayer.MainActivity
import com.cc3301.ccplayer.R
import com.cc3301.ccplayer.library.CachedMediaPreviewSource
import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.smb.SmbPlaybackFailure
import com.cc3301.ccplayer.library.MediaPreviewSource
import com.cc3301.ccplayer.progress.RoomPlaybackProgressRepository
import com.cc3301.ccplayer.settings.SettingsRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 前台播放服务：唯一持有 mpv 实例、播放控制层与 MediaSession，界面只绑定取用。
 */
class PlaybackService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var playbackEngine: MpvPlaybackEngine
    private lateinit var playbackController: PlaybackController
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioOutputMonitor: AudioOutputMonitor
    private lateinit var audioFocus: AudioFocusRequester
    private lateinit var audioFocusPolicy: AudioFocusPolicy
    private lateinit var backgroundPolicy: BackgroundPlaybackPolicy
    private lateinit var coverCache: NotificationCoverCache

    /** 系统媒体封面的进程级预览源：生成用同一个抽帧许可，转屏与界面重建后复用。 */
    private val mediaPreview: MediaPreviewSource get() = (application as CcPlayerApplication).mediaPreview

    /** 播放这一路读的失败分类：SMB 会话层在失败现场判定，界面没绑定时也照样生效。 */
    private fun classifyPlaybackFailure(location: String): PlaybackTransportFailure? =
        when ((application as CcPlayerApplication).smbSessions.playbackFailure(location)) {
            SmbPlaybackFailure.Transport -> PlaybackTransportFailure.Transport
            SmbPlaybackFailure.Unreachable -> PlaybackTransportFailure.Unreachable
            null -> null
        }

    private val stateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 通知刷新串行化：状态与每秒进度都可能触发，只保留最新一次。 */
    private var refreshJob: Job? = null
    private val progressTrigger = NotificationProgressTrigger()
    private var appIconBitmap: Bitmap? = null
    private var coverBitmapPath: String? = null
    private var coverBitmap: Bitmap? = null
    /** 系统媒体封面生成：任务与补发计数在进程级，服务重建后仍然有效。 */
    private val systemCovers: SystemCoverRequests get() = (application as CcPlayerApplication).systemCovers
    private var grantedCoverUri: Uri? = null

    private val fileProviderAuthority: String get() = "$packageName.fileprovider"

    /** 播放引擎接缝：挂载恢复只按 libmpv 操作使用，不依赖具体实现。 */
    val engine: PlaybackEngine get() = playbackEngine

    val controller: PlaybackController get() = playbackController

    override fun onCreate() {
        super.onCreate()
        val app = application as CcPlayerApplication
        val diagnostics = app.diagnostics
        playbackEngine = MpvPlaybackEngine(
            applicationContext,
            cacheDir.absolutePath,
            diagnostics,
            app.subtitleFonts,
        )
        playbackController = PlaybackController(
            playbackEngine,
            RoomPlaybackProgressRepository.create(this),
            scope,
            marshalCallbacks = true,
            diagnostics = diagnostics,
            classifyPlaybackFailure = ::classifyPlaybackFailure,
        )
        // 网络字节源出口由播放服务接上并按服务生命周期关闭，不随播放页销毁释放（ADR-0066）。
        val playbackSources = app.playbackSources
        playbackController.attachNetworkSources(
            discardByteSources = { playbackSources.discardByteSources() },
            retain = { locations -> playbackSources.retain(locations) },
        )
        backgroundPolicy = BackgroundPlaybackPolicy(
            pausePlayback = playbackController::pauseForBackground,
            onPolicyChanged = ::requestRefresh,
        )
        audioFocusPolicy = AudioFocusPolicy(
            pausePlayback = playbackController::pause,
            // 播完停在末帧时，焦点恢复不能把已经结束的会话重新播起来。
            resumePlayback = {
                if (playbackController.state.value != PlaybackState.Ended) playbackController.resume()
            },
            setDucked = { ducked ->
                playbackEngine.setVolumePercent(if (ducked) DUCK_VOLUME_PERCENT else FULL_VOLUME_PERCENT)
            },
            isPaused = {
                val state = playbackController.state.value
                // 加载/切集阶段也可能已经被用户按了暂停：按播放意图判断，不只看状态。
                state == PlaybackState.Paused || state == PlaybackState.Ended ||
                    playbackController.playPauseIntentPaused.value
            },
        )
        audioFocus = AudioFocusRequester(this) { change ->
            audioFocusPolicy.onFocusChange(change)
            // 永久丢失后不再持有焦点；下次要出声时重新申请，拿不到就继续停住。
            if (change == AudioFocusChange.Loss) audioFocus.abandon()
        }
        playbackEngine.initialize()
        audioOutputMonitor = AndroidAudioOutputMonitor(this)
        audioOutputMonitor.start(playbackController::handleAudioOutputLost)
        coverCache = NotificationCoverCache(CachedMediaPreviewSource.thumbnailCache(applicationContext))
        createNotificationChannel()
        setUpMediaSession()
        startForeground(
            NOTIFICATION_ID,
            buildNotification(notificationContent(currentMedia(), coverFile = null), appIconBitmap()),
        )
        stateScope.launch {
            combine(
                playbackController.state,
                playbackController.switching,
                playbackController.restoring,
                playbackController.currentIndex,
                playbackController.playlist,
            ) { _, _, _, _, _ -> Unit }
                .combine(playbackController.playPauseIntentPaused) { _, _ -> Unit }
                .collect { requestRefresh() }
        }
        stateScope.launch {
            combine(
                playbackController.currentIndex,
                playbackController.playlist,
            ) { index, playlist -> playlist.getOrNull(index) }
                .distinctUntilChanged()
                .collect { media -> media?.let(::requestSystemCover) }
        }
        // 焦点跟随播放状态：开始或继续播放前先确保拿到；停住或结束会释放并回基准音量。
        // 暂停不释放；退后台不触发任何焦点命令。
        stateScope.launch {
            playbackController.state.collect { state ->
                when (state) {
                    PlaybackState.Loading, PlaybackState.Playing -> {
                        // 拿不到焦点就不出声：延迟授予会等 GAIN 回调再按恢复意图继续。
                        if (!audioFocus.request()) audioFocusPolicy.waitForFocus()
                    }
                    PlaybackState.Paused -> Unit
                    PlaybackState.Idle, PlaybackState.Ended -> {
                        audioFocus.abandon()
                        audioFocusPolicy.reset()
                    }
                }
            }
        }
        stateScope.launch {
            playbackController.progress.collect { current ->
                if (progressTrigger.shouldRefresh(playbackController.state.value, current)) {
                    requestRefresh()
                }
            }
        }
        stateScope.launch {
            var notPlayingElapsed = 0L
            while (isActive) {
                delay(NOTIFICATION_REFRESH_INTERVAL_MILLIS)
                if (notificationRefreshIntervalMillis(playbackController.state.value) != null) {
                    notPlayingElapsed = 0L
                    requestRefresh()
                } else if (currentMedia() != null) {
                    notPlayingElapsed += NOTIFICATION_REFRESH_INTERVAL_MILLIS
                    if (notPlayingElapsed >= NOTIFICATION_NOT_PLAYING_REFRESH_INTERVAL_MILLIS) {
                        notPlayingElapsed = 0L
                        requestRefresh()
                    }
                }
            }
        }
        scope.launch {
            SettingsRepository.create(applicationContext).backgroundPlayback.collect { enabled ->
                backgroundPolicy.setBackgroundPlaybackEnabled(enabled)
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        MediaSessionAction.fromIntentAction(intent?.action)?.let(::dispatch)
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        stateScope.cancel()
        scope.cancel()
        audioOutputMonitor.stop()
        audioFocus.abandon()
        // 暂降期间结束也要把音量恢复到基准，不能把 20% 带进下一次会话。
        audioFocusPolicy.reset()
        grantedCoverUri?.let {
            runCatching { revokeUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        mediaSession.isActive = false
        mediaSession.release()
        playbackEngine.release()
        (application as CcPlayerApplication).closePlaybackSources()
        super.onDestroy()
    }

    /** 同进程绑定，界面直接用这个拿引擎与播放控制层。 */
    inner class LocalBinder : Binder() {
        val engine: PlaybackEngine get() = this@PlaybackService.engine

        val controller: PlaybackController get() = this@PlaybackService.controller

        /** 只把任务投递到视频输出线程；挂载策略不在这里。 */
        internal fun postToVideoOutput(task: () -> Unit) {
            this@PlaybackService.playbackEngine.postToVideoOutput(task)
        }

        /** 后台播放关闭且已退到后台：此时播放已按策略暂停。 */
        val blocksBackgroundPlayback: Boolean
            get() = this@PlaybackService.backgroundPolicy.blocksBackgroundPlayback

        /** 界面只上报前后台；暂停与通知动作由服务内的策略统一决定。 */
        fun setAppInForeground(foreground: Boolean) {
            // 切集计时按真实前后台挂起，与 Surface 是否还在无关。
            this@PlaybackService.playbackController.setAppInForeground(foreground)
            this@PlaybackService.backgroundPolicy.setAppInForeground(foreground)
        }
    }

    /** 通知栏与系统媒体控制都经 MediaSession 回调到同一个播放控制层。 */
    private fun setUpMediaSession() {
        mediaSession = MediaSessionCompat(this, MEDIA_SESSION_TAG).apply {
            setCallback(
                object : MediaSessionCompat.Callback() {
                    override fun onPlay() = dispatch(MediaSessionAction.Play)

                    override fun onPause() = dispatch(MediaSessionAction.Pause)

                    override fun onSkipToNext() = dispatch(MediaSessionAction.Next)

                    override fun onSkipToPrevious() = dispatch(MediaSessionAction.Previous)

                    override fun onSeekTo(pos: Long) = seekTo(pos)
                },
            )
            isActive = true
            // 点通知卡片或系统媒体控制回到已有播放会话的播放页。
            val openPlayer = openPlayerIntent()
            setSessionActivity(openPlayer)
            setPlaybackState(
                playbackState(
                    playbackController.state.value,
                    notificationContent(currentMedia(), coverFile = null),
                ),
            )
        }
    }

    /** 按策略决定通知栏动作是否执行；加载阶段不参与拦截。 */
    private fun dispatch(action: MediaSessionAction) {
        val controller = playbackController
        dispatchMediaAction(
            action,
            blocksBackgroundPlayback = backgroundPolicy.blocksBackgroundPlayback,
        ) { allowedAction ->
            backgroundPolicy.dispatch(allowedAction) { passed -> passed.applyTo(controller) }
        }
    }

    /** 系统拖动定位：只在可拖动时落到播放位置，位置回调到达后由通知刷新跟随。 */
    private fun seekTo(positionMillis: Long) {
        val controller = playbackController
        val state = controller.state.value
        val switching = controller.switching.value
        if (!mediaSeekAllowed(
                state = state,
                hasMedia = currentMedia() != null,
                switching = switching,
                initialLoading = isInitialLoading(state, switching),
                restoring = controller.restoring.value,
                blocksBackgroundPlayback = backgroundPolicy.blocksBackgroundPlayback,
            )
        ) {
            return
        }
        controller.seekTo(positionMillis)
    }

    /** 状态、加载阶段、前后台或播放位置变化时同步 MediaSession 与通知栏。 */
    private fun requestRefresh() {
        refreshJob?.cancel()
        refreshJob = stateScope.launch { refreshPlaybackControls() }
    }

    private suspend fun refreshPlaybackControls() {
        val state = playbackController.state.value
        val media = currentMedia()
        val coverFile = coverCache.file(media)
        val content = notificationContent(media, coverFile)
        val coverBitmap = coverBitmap(content.coverFile)
        mediaSession.setMetadata(mediaMetadata(content, coverUri(content.coverFile)))
        mediaSession.setPlaybackState(playbackState(state, content))
        startForeground(NOTIFICATION_ID, buildNotification(content, coverBitmap))
        systemCoverRetryTarget(media, coverFile)?.let(::requestSystemCoverRetry)
    }

    private fun currentMedia(): MediaFile? {
        val controller = playbackController
        return controller.playlist.value.getOrNull(controller.currentIndex.value)
    }

    private fun notificationContent(media: MediaFile?, coverFile: File?): MediaNotificationContent {
        return mediaNotificationContent(
            media = media,
            progress = playbackController.progress.value,
            playPauseIntentPaused = playbackController.playPauseIntentPaused.value,
            blocksBackgroundPlayback = backgroundPolicy.blocksBackgroundPlayback,
            coverFile = coverFile,
            fallbackTitle = getString(R.string.app_name),
        )
    }

    /** 换媒体时生成系统媒体封面：独立大图条目，排在列表首屏出图之后。 */
    private fun requestSystemCover(media: MediaFile) = systemCovers.switchTo(media) { generateSystemCover(media) }

    /** 通知刷新发现当前媒体没有系统封面时补发一次生成，补上的封面由下一次刷新上屏。 */
    private fun requestSystemCoverRetry(media: MediaFile) = systemCovers.claimRetry(media) { generateSystemCover(media) }

    /** 生成走进程级范围，离开播放页不取消；跑完再刷新一次通知，服务已销毁时该刷新不产生副作用。 */
    private suspend fun generateSystemCover(media: MediaFile) {
        mediaPreview.systemCover(media)
        requestRefresh()
    }

    /** 封面解码放到 IO 并按文件路径复用，换媒体时丢弃旧位图；系统封面已按 1024 上限落盘，不再降采样。 */
    private suspend fun coverBitmap(file: File?): Bitmap {
        if (file == null) {
            coverBitmapPath = null
            coverBitmap = null
            return appIconBitmap()
        }
        val path = file.absolutePath
        if (coverBitmapPath == path) coverBitmap?.let { return it }
        val decoded = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath) }
        if (decoded == null) {
            coverBitmapPath = null
            coverBitmap = null
            return appIconBitmap()
        }
        coverBitmapPath = path
        coverBitmap = decoded
        return decoded
    }

    private fun coverUri(file: File?): Uri? {
        val uri = file?.let {
            runCatching { FileProvider.getUriForFile(this, fileProviderAuthority, it) }.getOrNull()
        }
        val previous = grantedCoverUri
        if (previous != null && previous != uri) {
            runCatching { revokeUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            grantedCoverUri = null
        }
        if (uri == null) return null
        if (grantedCoverUri != uri) {
            runCatching {
                grantUriPermission(SYSTEM_UI_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.onSuccess { grantedCoverUri = uri }
        }
        return uri
    }

    /**
     * 封面取不到时的回退图标：直接把应用图标的前景层画在图标底色上。
     * 不能用 [android.content.pm.PackageManager.getApplicationIcon]：它返回自适应图标，
     * 按画布直接绘制会叠出多层三角。
     */
    private fun appIconBitmap(): Bitmap {
        appIconBitmap?.let { return it }
        val bitmap = createBitmap(APP_ICON_SIZE, APP_ICON_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(getColor(R.color.ic_launcher_background))
        getDrawable(R.drawable.ic_launcher_foreground)?.let { foreground ->
            foreground.setBounds(0, 0, APP_ICON_SIZE, APP_ICON_SIZE)
            foreground.draw(canvas)
        }
        appIconBitmap = bitmap
        return bitmap
    }

    private fun mediaMetadata(content: MediaNotificationContent, coverUri: Uri?): MediaMetadataCompat {
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, content.title)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, content.durationMillis)
        coverUri?.let { builder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, it.toString()) }
        return builder.build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel_playback), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun buildNotification(content: MediaNotificationContent, cover: Bitmap): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(content.title)
            .setContentText(getString(R.string.notification_playing))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setLargeIcon(cover)
            .setOngoing(true)
            .setSilent(true)
        content.actions.forEach { action ->
            builder.addAction(actionIcon(action), actionLabel(action), actionIntent(action))
        }
        return builder
            .setContentIntent(openPlayerIntent())
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(*content.actions.indices.toList().toIntArray()),
            )
            .build()
    }

    /** 通知卡片的点击入口：拉起已存在的界面并落在播放页。 */
    private fun openPlayerIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = OPEN_PLAYER_ACTION
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            OPEN_PLAYER_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun actionIcon(action: MediaSessionAction): Int = when (action) {
        MediaSessionAction.Play -> android.R.drawable.ic_media_play
        MediaSessionAction.Pause -> android.R.drawable.ic_media_pause
        MediaSessionAction.Previous -> android.R.drawable.ic_media_previous
        MediaSessionAction.Next -> android.R.drawable.ic_media_next
    }

    private fun actionLabel(action: MediaSessionAction): String = getString(
        when (action) {
            MediaSessionAction.Play -> R.string.player_resume
            MediaSessionAction.Pause -> R.string.player_pause
            MediaSessionAction.Previous -> R.string.player_previous
            MediaSessionAction.Next -> R.string.player_next
        },
    )

    /** 通知栏按钮回自己的服务，由 [onStartCommand] 转成控制层调用。 */
    private fun actionIntent(action: MediaSessionAction): PendingIntent = PendingIntent.getService(
        this,
        action.ordinal,
        Intent(this, PlaybackService::class.java).setAction(action.intentAction),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun playbackState(state: PlaybackState, content: MediaNotificationContent): PlaybackStateCompat {
        val switching = playbackController.switching.value
        val seekable = mediaSeekAllowed(
            state = state,
            hasMedia = currentMedia() != null,
            switching = switching,
            initialLoading = isInitialLoading(state, switching),
            restoring = playbackController.restoring.value,
            blocksBackgroundPlayback = backgroundPolicy.blocksBackgroundPlayback,
        )
        return PlaybackStateCompat.Builder()
            .setActions(playbackStateActions(content.actions, seekable))
            .setState(
                when (state) {
                    PlaybackState.Idle -> PlaybackStateCompat.STATE_NONE
                    PlaybackState.Loading -> PlaybackStateCompat.STATE_BUFFERING
                    PlaybackState.Playing -> PlaybackStateCompat.STATE_PLAYING
                    PlaybackState.Paused -> PlaybackStateCompat.STATE_PAUSED
                    PlaybackState.Ended -> PlaybackStateCompat.STATE_STOPPED
                },
                content.positionMillis,
                if (state == PlaybackState.Playing) 1f else 0f,
            )
            .build()
    }

    private companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = 1
        const val MEDIA_SESSION_TAG = "ccplayer-playback"
        const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        const val OPEN_PLAYER_REQUEST_CODE = 100
        const val APP_ICON_SIZE = 192

        /** 音频焦点暂降时的输出音量百分比；拿到焦点后回到满音量。 */
        const val DUCK_VOLUME_PERCENT = 20
        const val FULL_VOLUME_PERCENT = 100
    }
}
