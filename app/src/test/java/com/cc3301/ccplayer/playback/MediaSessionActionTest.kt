package com.cc3301.ccplayer.playback

import android.support.v4.media.session.PlaybackStateCompat
import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知栏媒体动作到控制层的映射，以及播放/暂停按钮随播放状态切换。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaSessionActionTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()
    private val dispatcher = UnconfinedTestDispatcher()
    private val controller = PlaybackController(
        engine,
        progress,
        CoroutineScope(dispatcher),
        nowMillis = { dispatcher.scheduler.currentTime },
        classifyPlaybackFailure = { null },
    )

    @Test
    fun `the pause action pauses the session`() {
        open("ep1.mkv", "ep2.mkv", current = "ep1.mkv")
        engine.reportMediaLoaded()

        MediaSessionAction.Pause.applyTo(controller)

        assertEquals(1, engine.pauseCalls)
    }

    @Test
    fun `the play action resumes the session`() {
        open("ep1.mkv", "ep2.mkv", current = "ep1.mkv")
        controller.pause()

        MediaSessionAction.Play.applyTo(controller)

        assertEquals(1, engine.resumeCalls)
    }

    @Test
    fun `the play action after playback ended reopens the current file`() {
        open("ep1.mkv", "ep2.mkv", current = "ep2.mkv")
        engine.reportMediaLoaded()
        engine.reportPlaybackEnded()

        MediaSessionAction.Play.applyTo(controller)

        assertEquals(PlaybackState.Loading, controller.state.value)
        assertEquals(listOf("root/ep2.mkv", "root/ep2.mkv"), engine.startedUrls)
    }

    @Test
    fun `the next action plays the next episode`() {
        open("ep1.mkv", "ep2.mkv", current = "ep1.mkv")
        engine.reportMediaLoaded()

        MediaSessionAction.Next.applyTo(controller)

        assertEquals(listOf("root/ep1.mkv", "root/ep2.mkv"), engine.startedUrls)
    }

    @Test
    fun `the previous action plays the previous episode`() {
        open("ep1.mkv", "ep2.mkv", current = "ep2.mkv")
        engine.reportMediaLoaded()

        MediaSessionAction.Previous.applyTo(controller)

        assertEquals(listOf("root/ep2.mkv", "root/ep1.mkv"), engine.startedUrls)
    }

    @Test
    fun `播放意图是继续时通知栏显示暂停`() {
        assertEquals(MediaSessionAction.Pause, mediaSessionActionFor(playPauseIntentPaused = false))
    }

    @Test
    fun `播放意图是暂停时通知栏显示播放`() {
        assertEquals(MediaSessionAction.Play, mediaSessionActionFor(playPauseIntentPaused = true))
    }

    @Test
    fun `every notification button intent maps back to its action`() {
        assertEquals(
            MediaSessionAction.entries,
            MediaSessionAction.entries.map { MediaSessionAction.fromIntentAction(it.intentAction) },
        )
    }

    @Test
    fun `an intent action that is not from the notification maps to no action`() {
        assertNull(MediaSessionAction.fromIntentAction("android.intent.action.VIEW"))
        assertNull(MediaSessionAction.fromIntentAction(null))
    }

    @Test
    fun `媒体动作只在后台关闭时收窄到暂停`() {
        MediaSessionAction.entries.forEach { action ->
            assertTrue(action.name, mediaActionAllowed(action))
            assertEquals(
                action.name,
                action == MediaSessionAction.Pause,
                mediaActionAllowed(action, blocksBackgroundPlayback = true),
            )
        }
    }

    @Test
    fun `dispatch 不按加载阶段收窄动作`() {
        val applied = mutableListOf<MediaSessionAction>()

        MediaSessionAction.entries.forEach { action ->
            dispatchMediaAction(action) { applied += it }
        }

        assertEquals(MediaSessionAction.entries, applied)
    }

    @Test
    fun `dispatch 在后台关闭时只放行暂停`() {
        val applied = mutableListOf<MediaSessionAction>()

        MediaSessionAction.entries.forEach { action ->
            dispatchMediaAction(action, blocksBackgroundPlayback = true) { applied += it }
        }

        assertEquals(listOf(MediaSessionAction.Pause), applied)
    }

    @Test
    fun `seek is blocked while loading switching or restoring`() {
        assertFalse(
            mediaSeekAllowed(
                state = PlaybackState.Loading,
                hasMedia = true,
                switching = false,
                initialLoading = true,
                restoring = false,
                blocksBackgroundPlayback = false,
            ),
        )
        assertFalse(
            mediaSeekAllowed(
                state = PlaybackState.Paused,
                hasMedia = true,
                switching = true,
                initialLoading = false,
                restoring = false,
                blocksBackgroundPlayback = false,
            ),
        )
        assertFalse(
            mediaSeekAllowed(
                state = PlaybackState.Paused,
                hasMedia = true,
                switching = false,
                initialLoading = false,
                restoring = true,
                blocksBackgroundPlayback = false,
            ),
        )
    }

    @Test
    fun `seek is blocked without media and when background playback is off in background`() {
        assertFalse(
            mediaSeekAllowed(
                state = PlaybackState.Playing,
                hasMedia = false,
                switching = false,
                initialLoading = false,
                restoring = false,
                blocksBackgroundPlayback = false,
            ),
        )
        assertFalse(
            mediaSeekAllowed(
                state = PlaybackState.Playing,
                hasMedia = true,
                switching = false,
                initialLoading = false,
                restoring = false,
                blocksBackgroundPlayback = true,
            ),
        )
    }

    @Test
    fun `seek action is declared only when seeking is allowed`() {
        val actions = listOf(MediaSessionAction.Previous, MediaSessionAction.Pause, MediaSessionAction.Next)

        assertEquals(
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT,
            playbackStateActions(actions),
        )
        assertEquals(
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SEEK_TO,
            playbackStateActions(actions, seekable = true),
        )
    }

    private fun open(vararg names: String, current: String) {
        val files = names.map { MediaFile(name = it, location = "root/$it") }
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first { it.name == current })
    }
}