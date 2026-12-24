package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.playback.FakePlaybackEngine
import com.cc3301.ccplayer.playback.LoopMode
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.PlaybackProgress
import com.cc3301.ccplayer.playback.PlaybackState
import com.cc3301.ccplayer.playback.SleepTimerOption
import com.cc3301.ccplayer.playback.SleepTimerState
import com.cc3301.ccplayer.playback.TEST_ENTRY_GENERATION
import com.cc3301.ccplayer.playback.openPlaylistForTest
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import com.cc3301.ccplayer.settings.OrientationMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 播放页事实装配：控制层状态收成一份快照，会话/加载/内容只从这份快照派生。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerScreenFactsAssemblyTest {

    private val files = listOf(
        MediaFile(name = "ep1.mkv", location = "root/ep1.mkv"),
        MediaFile(name = "ep2.mkv", location = "root/ep2.mkv"),
    )

    @Test
    fun `初始快照取控制层当前值`() = runTest {
        val engine = FakePlaybackEngine()
        val controller = controller(engine)
        controller.setDecodeMode(DecodeMode.Software)
        controller.setLoopMode(LoopMode.SingleLoop)
        controller.startSleepTimer(SleepTimerOption.EndOfEpisode)

        val assembly = PlayerScreenFactsAssembly(controller)

        val facts = assembly.facts.value
        assertEquals(PlaybackState.Loading, facts.playbackState)
        assertEquals(DecodeMode.Software, facts.menu.decodeMode)
        assertEquals(LoopMode.SingleLoop, facts.menu.loopMode)
        assertEquals(SleepTimerOption.EndOfEpisode, facts.menu.sleepTimerOption)
        assertEquals(SleepTimerState.EndOfEpisode, facts.menu.sleepTimerState)
        assertEquals(files, facts.content.playlist)
        assertEquals(0, facts.currentIndex)
        assertEquals(files.first(), facts.currentMedia)
    }

    @Test
    fun `控制层状态变化写入同一份快照`() = runTest {
        val engine = FakePlaybackEngine()
        val controller = controller(engine, open = false)
        val assembly = PlayerScreenFactsAssembly(controller)
        val job = assembly.start(CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        controller.setDecodeMode(DecodeMode.Software)
        assertEquals(DecodeMode.Software, assembly.facts.value.menu.decodeMode)

        controller.setLoopMode(LoopMode.ListLoop)
        assertEquals(LoopMode.ListLoop, assembly.facts.value.menu.loopMode)

        controller.startSleepTimer(SleepTimerOption.EndOfEpisode)
        assertEquals(SleepTimerOption.EndOfEpisode, assembly.facts.value.menu.sleepTimerOption)
        assertEquals(SleepTimerState.EndOfEpisode, assembly.facts.value.menu.sleepTimerState)

        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        assertEquals(PlaybackState.Loading, assembly.facts.value.playbackState)
        assertEquals(files, assembly.facts.value.content.playlist)
        assertEquals(files.first(), assembly.facts.value.currentMedia)

        job.cancel()
    }

    @Test
    fun `会话事实从快照、入口阶段与宿主菜单合成`() {
        val song = MediaFile(name = "主题曲.mp3", location = "root/主题曲.mp3")
        val facts = PlayerScreenFacts(
            playbackState = PlaybackState.Playing,
            playPauseIntentPaused = false,
            progress = PlaybackProgress(positionMillis = 12_000, durationMillis = 60_000),
            currentIndex = 0,
            content = PlayerScreenContent(playlist = listOf(song)),
            menu = PlayerMenuFacts(decodeMode = DecodeMode.Software, loopMode = LoopMode.SingleLoop),
        )
        val host = PlayerHostMenuFacts(
            orientationMode = OrientationMode.FollowVideo,
            screenOrientation = ScreenOrientation.Landscape,
            autoPlayNext = true,
        )

        val session = facts.session(entryPhase = EntryPhase.Preparing, preparesInPage = true, host = host)

        assertTrue(session.progress.playing)
        assertTrue(session.progress.audioTarget)
        assertEquals(12_000L, session.progress.progress.positionMillis)
        assertEquals(PlayerScreenPhase.Preparing, session.loading.phase)
        assertTrue(session.loading.opening)
        assertEquals(DecodeMode.Software, session.menu.decodeMode)
        assertEquals(LoopMode.SingleLoop, session.menu.loopMode)
        assertEquals(host, session.menu.host)
        assertFalse(session.progress.playPauseIntentPaused)
    }

    @Test
    fun `加载事实沿用控制层缓冲与入口阶段，并接受状态覆盖`() {
        val facts = PlayerScreenFacts(playbackState = PlaybackState.Loading, buffering = false)

        val loading = facts.loading(entryPhase = EntryPhase.Accepted, preparesInPage = true)
        assertEquals(PlayerScreenPhase.Loading, loading.phase)
        assertTrue(loading.buffering)
        assertFalse(loading.opening)

        val ready = facts.loading(
            entryPhase = EntryPhase.Accepted,
            preparesInPage = true,
            playbackState = PlaybackState.Playing,
        )
        assertEquals(PlayerScreenPhase.Ready, ready.phase)
        assertFalse(ready.buffering)
    }

    @Test
    fun `内容事实只在快照上覆盖封面`() {
        val content = PlayerScreenContent(playlist = files)
        val facts = PlayerScreenFacts(content = content)
        val cover = File("cover.jpg")

        assertEquals(content.copy(coverFile = cover), facts.withCover(cover))
        assertEquals(content, facts.content)
    }

    private fun TestScope.controller(engine: FakePlaybackEngine, open: Boolean = true): PlaybackController {
        val controller = PlaybackController(
            engine,
            FakePlaybackProgressRepository(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            nowMillis = { testScheduler.currentTime },
            classifyPlaybackFailure = { null },
        )
        if (open) {
            controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
        }
        return controller
    }
}
