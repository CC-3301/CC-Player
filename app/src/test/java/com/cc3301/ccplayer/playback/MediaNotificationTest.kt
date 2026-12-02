package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.SYSTEM_COVER_MAX_SIZE
import com.cc3301.ccplayer.library.ThumbnailCache
import com.cc3301.ccplayer.library.ThumbnailPolicy
import com.cc3301.ccplayer.library.previewTargetWidth
import com.cc3301.ccplayer.library.thumbnailCacheKey
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 媒体通知展示内容：标题去扩展名、时长与播放页一致、封面命中/回退/后补图与刷新节奏。
 */
class MediaNotificationTest {

    private val directory: File = Files.createTempDirectory("notification-cover").toFile()
    private val cache = ThumbnailCache(directory = directory, maxBytes = 64)

    private fun cacheKey(media: MediaFile, policy: ThumbnailPolicy = ThumbnailPolicy()) =
        thumbnailCacheKey(media, policy, previewTargetWidth(media, policy))

    private fun systemCoverKey(media: MediaFile, policy: ThumbnailPolicy = ThumbnailPolicy()) =
        thumbnailCacheKey(media, policy, SYSTEM_COVER_MAX_SIZE)

    @After
    fun deleteDirectory() {
        directory.deleteRecursively()
    }

    @Test
    fun `video title drops the extension`() {
        assertEquals("第 1 集", notificationTitle("第 1 集.mkv"))
    }

    @Test
    fun `audio title drops the extension`() {
        assertEquals("track", notificationTitle("track.flac"))
    }

    @Test
    fun `title without an extension stays unchanged`() {
        assertEquals("README", notificationTitle("README"))
    }

    @Test
    fun `hidden file keeps its leading dot`() {
        assertEquals(".nomedia", notificationTitle(".nomedia"))
    }

    @Test
    fun `notification content uses the title duration and position from current media`() {
        val content = content(
            media = MediaFile(name = "第 1 集.mkv", location = "root/第 1 集.mkv"),
            progress = PlaybackProgress(positionMillis = 12_000, durationMillis = 93_000),
        )

        assertEquals("第 1 集", content.title)
        assertEquals(93_000L, content.durationMillis)
        assertEquals(12_000L, content.positionMillis)
    }

    @Test
    fun `missing media falls back to the app title`() {
        assertEquals("CC Player", content(media = null).title)
    }

    @Test
    fun `cover uses the system cover entry when present`() = runBlocking {
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv", lastModified = 100)
        val saved = cache.save(systemCoverKey(media), byteArrayOf(1, 2, 3))
        val covers = NotificationCoverCache(cache)

        val content = content(media = media, coverFile = covers.file(media))

        assertEquals(saved, content.coverFile)
    }

    @Test
    fun `cover does not reuse the smaller list thumbnail`() = runBlocking {
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv", lastModified = 100)
        cache.save(cacheKey(media), byteArrayOf(1, 2, 3))

        assertNull(NotificationCoverCache(cache).file(media))
    }

    @Test
    fun `cover falls back when the system cover is missing`() = runBlocking {
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv", lastModified = 100)

        val content = content(media = media, coverFile = NotificationCoverCache(cache).file(media))

        assertNull(content.coverFile)
    }

    @Test
    fun `a system cover written after the first miss is picked up`() = runBlocking {
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv", lastModified = 100)
        val covers = NotificationCoverCache(cache)

        assertNull(covers.file(media))
        val saved = cache.save(systemCoverKey(media), byteArrayOf(4, 5, 6))

        assertEquals(saved, covers.file(media))
    }

    @Test
    fun `a cached system cover stays valid without expiry`() = runBlocking {
        var now = 1_000L
        val policy = ThumbnailPolicy()
        val persistentCache = ThumbnailCache(directory = directory, maxBytes = 64, clock = { now })
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv")
        persistentCache.save(systemCoverKey(media, policy), byteArrayOf(7, 8, 9))
        val covers = NotificationCoverCache(persistentCache, policy)

        assertEquals(persistentCache.file(systemCoverKey(media, policy)), covers.file(media))

        now += 365L * 24 * 60 * 60 * 1000
        assertEquals(persistentCache.file(systemCoverKey(media, policy)), covers.file(media))
    }

    @Test
    fun `progress refreshes every second while playing`() {
        assertEquals(1_000L, notificationRefreshIntervalMillis(PlaybackState.Playing))
    }

    @Test
    fun `progress refresh stops outside playback`() {
        assertNull(notificationRefreshIntervalMillis(PlaybackState.Idle))
        assertNull(notificationRefreshIntervalMillis(PlaybackState.Loading))
        assertNull(notificationRefreshIntervalMillis(PlaybackState.Paused))
        assertNull(notificationRefreshIntervalMillis(PlaybackState.Ended))
    }

    @Test
    fun `playing position changes wait for the per-second ticker`() {
        assertFalse(
            shouldRefreshNotification(
                PlaybackState.Playing,
                previous = PlaybackProgress(positionMillis = 1_000, durationMillis = 90_000),
                current = PlaybackProgress(positionMillis = 2_000, durationMillis = 90_000),
            ),
        )
    }

    @Test
    fun `paused seek refreshes when the position callback arrives`() {
        val previous = PlaybackProgress(positionMillis = 1_000, durationMillis = 90_000)
        val current = PlaybackProgress(positionMillis = 2_000, durationMillis = 90_000)

        assertTrue(shouldRefreshNotification(PlaybackState.Paused, previous, current))
        assertEquals(
            2_000L,
            content(
                media = MediaFile(name = "a.mkv", location = "root/a.mkv"),
                progress = current,
            ).positionMillis,
        )
    }

    @Test
    fun `duration changes refresh while playing`() {
        assertTrue(
            shouldRefreshNotification(
                PlaybackState.Playing,
                PlaybackProgress(positionMillis = 1_000, durationMillis = 0),
                PlaybackProgress(positionMillis = 1_000, durationMillis = 90_000),
            ),
        )
    }

    @Test
    fun `service progress trigger refreshes on a paused seek callback`() {
        val trigger = NotificationProgressTrigger()
        trigger.shouldRefresh(PlaybackState.Playing, PlaybackProgress(durationMillis = 90_000))

        assertFalse(
            trigger.shouldRefresh(
                PlaybackState.Playing,
                PlaybackProgress(positionMillis = 500, durationMillis = 90_000),
            ),
        )
        assertFalse(
            trigger.shouldRefresh(
                PlaybackState.Playing,
                PlaybackProgress(positionMillis = 1_000, durationMillis = 90_000),
            ),
        )
        assertTrue(
            trigger.shouldRefresh(
                PlaybackState.Paused,
                PlaybackProgress(positionMillis = 2_000, durationMillis = 90_000),
            ),
        )
    }

    @Test
    fun `系统封面补发同一媒体最多三次`() {
        var now = 0L
        val retry = SystemCoverRetry { now }
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv")
        retry.started(media)
        var allowed = 0
        repeat(10) {
            now += 2_000L
            if (retry.allowsRetry(media, running = false)) allowed++
        }
        assertEquals(3, allowed)
    }

    @Test
    fun `系统封面补发两次之间至少间隔两秒`() {
        var now = 0L
        val retry = SystemCoverRetry { now }
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv")
        retry.started(media)
        now = 1_999L
        assertFalse(retry.allowsRetry(media, running = false))
        now = 2_000L
        assertTrue(retry.allowsRetry(media, running = false))
        now = 3_999L
        assertFalse(retry.allowsRetry(media, running = false))
        now = 4_000L
        assertTrue(retry.allowsRetry(media, running = false))
    }

    @Test
    fun `系统封面生成在跑时不补发`() {
        var now = 0L
        val retry = SystemCoverRetry { now }
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv")
        retry.started(media)
        now = 5_000L
        assertFalse(retry.allowsRetry(media, running = true))
        assertTrue(retry.allowsRetry(media, running = false))
    }

    @Test
    fun `换到另一部媒体后补发从零计`() {
        var now = 0L
        val retry = SystemCoverRetry { now }
        val first = MediaFile(name = "a.mkv", location = "root/a.mkv")
        val second = MediaFile(name = "b.mkv", location = "root/b.mkv")
        retry.started(first)
        repeat(3) {
            now += 2_000L
            assertTrue(retry.allowsRetry(first, running = false))
        }
        now += 2_000L
        assertFalse(retry.allowsRetry(first, running = false))
        retry.started(second)
        assertFalse(retry.allowsRetry(first, running = false))
        now += 2_000L
        assertTrue(retry.allowsRetry(second, running = false))
    }

    @Test
    fun `后台关闭时通知栏只留暂停`() {
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv")

        listOf(false, true).forEach { playPauseIntentPaused ->
            assertEquals(
                "$playPauseIntentPaused",
                listOf(MediaSessionAction.Pause),
                content(
                    media = media,
                    playPauseIntentPaused = playPauseIntentPaused,
                    blocksBackgroundPlayback = true,
                ).actions,
            )
        }
    }

    @Test
    fun `通知栏播放键跟播放意图不跟加载阶段`() {
        val media = MediaFile(name = "a.mkv", location = "root/a.mkv")

        assertEquals(
            listOf(MediaSessionAction.Previous, MediaSessionAction.Pause, MediaSessionAction.Next),
            content(media = media, playPauseIntentPaused = false).actions,
        )
        assertEquals(
            listOf(MediaSessionAction.Previous, MediaSessionAction.Play, MediaSessionAction.Next),
            content(media = media, playPauseIntentPaused = true).actions,
        )
    }

    @Test
    fun `seek is declared for playing and paused with media`() {
        assertTrue(seekAllowed(PlaybackState.Playing))
        assertTrue(seekAllowed(PlaybackState.Paused))
    }

    @Test
    fun `seek is not declared for idle or ended`() {
        assertFalse(seekAllowed(PlaybackState.Idle))
        assertFalse(seekAllowed(PlaybackState.Ended))
    }

    private fun seekAllowed(state: PlaybackState): Boolean = mediaSeekAllowed(
        state = state,
        hasMedia = true,
        switching = false,
        initialLoading = false,
        restoring = false,
        blocksBackgroundPlayback = false,
    )

    private fun content(
        media: MediaFile?,
        progress: PlaybackProgress = PlaybackProgress(),
        playPauseIntentPaused: Boolean = false,
        blocksBackgroundPlayback: Boolean = false,
        coverFile: File? = null,
    ): MediaNotificationContent = mediaNotificationContent(
        media = media,
        progress = progress,
        playPauseIntentPaused = playPauseIntentPaused,
        blocksBackgroundPlayback = blocksBackgroundPlayback,
        coverFile = coverFile,
        fallbackTitle = "CC Player",
    )
}
