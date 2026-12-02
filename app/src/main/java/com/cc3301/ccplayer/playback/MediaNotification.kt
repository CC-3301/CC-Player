package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.ThumbnailCache
import com.cc3301.ccplayer.library.ThumbnailPolicy
import com.cc3301.ccplayer.library.systemCoverCacheKey
import com.cc3301.ccplayer.library.systemMonotonicMillis
import java.io.File

/** 点击媒体通知回到播放页的入口动作。 */
const val OPEN_PLAYER_ACTION = "com.cc3301.ccplayer.action.OPEN_PLAYER"

/** 通知展示内容：标题、时长、封面文件与动作集合。 */
data class MediaNotificationContent(
    val title: String,
    val durationMillis: Long,
    val positionMillis: Long,
    val coverFile: File?,
    val actions: List<MediaSessionAction>,
)

/**
 * 按播放意图、当前媒体与后台策略生成通知内容。
 * 封面只给出缓存文件；取不到时由界面层退回应用图标。
 */
fun mediaNotificationContent(
    media: MediaFile?,
    progress: PlaybackProgress,
    playPauseIntentPaused: Boolean,
    blocksBackgroundPlayback: Boolean,
    coverFile: File?,
    fallbackTitle: String,
): MediaNotificationContent = MediaNotificationContent(
    title = media?.let { notificationTitle(it.name) } ?: fallbackTitle,
    durationMillis = notificationDurationMillis(progress),
    positionMillis = progress.positionMillis,
    coverFile = coverFile,
    actions = mediaNotificationActions(
        playPauseIntentPaused = playPauseIntentPaused,
        blocksBackgroundPlayback = blocksBackgroundPlayback,
    ),
)

/** 通知标题：文件名去掉最后一个扩展名；隐藏文件与无扩展名文件名原样保留。 */
fun notificationTitle(fileName: String): String {
    val dot = fileName.lastIndexOf('.')
    return if (dot > 0) fileName.substring(0, dot) else fileName
}

/** 通知显示的总时长与播放页一致，取自同一份播放进度。 */
fun notificationDurationMillis(progress: PlaybackProgress): Long = progress.durationMillis

/** 播放中约每秒刷新一次通知位置；其余状态不刷新。 */
fun notificationRefreshIntervalMillis(state: PlaybackState): Long? =
    if (state == PlaybackState.Playing) NOTIFICATION_REFRESH_INTERVAL_MILLIS else null

/**
 * 位置回调是否要立即刷新：播放中由每秒定时器负责，暂停时必须跟随位置变化，
 * 这样暂停态拖动定位后通知不会停在旧值。
 */
fun shouldRefreshNotification(
    state: PlaybackState,
    previous: PlaybackProgress,
    current: PlaybackProgress,
): Boolean = state != PlaybackState.Playing || previous.durationMillis != current.durationMillis

/** 服务内的位置回调触发器：保留上一次进度，决定本次回调是否要刷新通知。 */
internal class NotificationProgressTrigger {
    private var previous = PlaybackProgress()

    fun shouldRefresh(state: PlaybackState, current: PlaybackProgress): Boolean {
        val refresh = shouldRefreshNotification(state, previous, current)
        previous = current
        return refresh
    }
}

/**
 * 系统媒体封面读取：每次都按缓存键向缓存查询，命中不跨刷新复用，
 * 文件被淘汰时能及时退回应用图标。只读缓存，生成由播放服务在换媒体时单独发起。
 */
internal class NotificationCoverCache(
    private val cache: ThumbnailCache,
    private val policy: ThumbnailPolicy = ThumbnailPolicy(),
) {
    suspend fun file(media: MediaFile?): File? {
        if (media == null) return null
        return cache.file(systemCoverCacheKey(media, policy))
    }
}

/**
 * 系统封面补发：通知刷新发现当前媒体没有系统封面时再发起一次生成。
 * 同一媒体最多补发 3 次，两次之间至少间隔 2 秒；生成在跑时不补发。
 */
internal class SystemCoverRetry(private val now: () -> Long = ::systemMonotonicMillis) {
    private var media: MediaFile? = null
    private var attempts = 0
    private var lastAttemptAt = 0L

    /** 换媒体发起生成：补发次数从零计，并以此刻作为下一次补发的计时起点。 */
    fun started(media: MediaFile) {
        this.media = media
        attempts = 0
        lastAttemptAt = now()
    }

    /** 本次刷新是否补发一次生成；返回 true 时记为已补发一次。 */
    fun allowsRetry(media: MediaFile, running: Boolean): Boolean {
        if (running || media != this.media) return false
        if (attempts >= MAX_ATTEMPTS) return false
        val current = now()
        if (current - lastAttemptAt < RETRY_INTERVAL_MILLIS) return false
        attempts += 1
        lastAttemptAt = current
        return true
    }

    private companion object {
        /** 同一媒体最多补发几次。 */
        const val MAX_ATTEMPTS = 3
        /** 两次补发之间的最短间隔。 */
        const val RETRY_INTERVAL_MILLIS = 2_000L
    }
}

const val NOTIFICATION_REFRESH_INTERVAL_MILLIS = 1_000L

/** 非播放中刷新通知的间隔：加载、暂停与结束时不产生每秒进度，按这个间隔刷新；与系统封面生成无关。 */
const val COVER_RETRY_INTERVAL_MILLIS = 2_000L
