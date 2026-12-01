package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放键的执行：只按播放意图取反，任何加载阶段都改写意图并当场发布；
 * 加载中的意图由首次就绪或切集就绪按最后一次收尾。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerPlayPauseIntentTest {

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
    fun `首次加载期间按暂停当场翻转意图并在就绪后保持暂停`() {
        openInitialLoading()
        assertFalse(controller.playPauseIntentPaused.value)

        controller.togglePlayPause()

        // 不等引擎回声：意图这时就是暂停，状态仍停在加载中。
        assertTrue(controller.playPauseIntentPaused.value)
        assertEquals(PlaybackState.Loading, controller.state.value)
        assertEquals(1, engine.pauseCalls)

        engine.reportMediaLoaded()

        assertEquals(PlaybackState.Paused, controller.state.value)
        assertTrue(controller.playPauseIntentPaused.value)
    }

    @Test
    fun `首次加载期间引擎暂停回声不改播放意图`() {
        openInitialLoading()

        engine.reportPauseChanged(true)
        assertFalse(controller.playPauseIntentPaused.value)
        engine.reportPauseChanged(false)
        assertFalse(controller.playPauseIntentPaused.value)

        // 用户按键照常改写意图，就绪后按它收尾。
        controller.togglePlayPause()
        assertTrue(controller.playPauseIntentPaused.value)
        engine.reportMediaLoaded()
        assertEquals(PlaybackState.Paused, controller.state.value)
    }

    @Test
    fun `切集期间连按两次按最后一次意图收尾`() {
        openSwitching()
        assertFalse(controller.playPauseIntentPaused.value)

        controller.togglePlayPause()
        assertTrue(controller.playPauseIntentPaused.value)

        controller.togglePlayPause()
        assertFalse(controller.playPauseIntentPaused.value)

        engine.reportMediaLoaded()

        assertEquals(PlaybackState.Playing, controller.state.value)
        assertFalse(controller.playPauseIntentPaused.value)
    }

    @Test
    fun `播完后点击重开当前文件`() {
        openPlaying()
        engine.reportPlaybackEnded()
        assertEquals(PlaybackState.Ended, controller.state.value)
        val startsBefore = engine.startedUrls.size

        controller.togglePlayPause()

        assertEquals(startsBefore + 1, engine.startedUrls.size)
        assertEquals(PlaybackState.Loading, controller.state.value)
    }

    @Test
    fun `引擎暂停回声写进播放意图`() {
        openPlaying()
        engine.reportPauseChanged(true)

        assertTrue(controller.playPauseIntentPaused.value)
        assertEquals(PlaybackState.Paused, controller.state.value)
    }

    private fun openInitialLoading() {
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(media), media)
        assertEquals(PlaybackState.Loading, controller.state.value)
    }

    private fun openPlaying() {
        openInitialLoading()
        engine.reportMediaLoaded()
        assertEquals(PlaybackState.Playing, controller.state.value)
    }

    private fun openSwitching() {
        val first = mediaFile("ep1.mkv")
        val second = mediaFile("ep2.mkv")
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(first, second), first)
        engine.reportMediaLoaded()
        controller.next()

        assertEquals(PlaybackState.Loading, controller.state.value)
        assertTrue(controller.switching.value)
    }

    private fun mediaFile(name: String): MediaFile =
        MediaFile(name = name, location = "root/$name")

    private companion object {
        val media = MediaFile(name = "episode1.mkv", location = "content://media/external/video/media/42")
    }
}
