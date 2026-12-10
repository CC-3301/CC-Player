package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.progress.FakePlaybackProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 打开另一个目标的交接：旧片立即停止出声、屏上旧画面撤掉铺黑，方向与比例按新目标判定；
 * 旧代际迟到的完成、出帧与失败一律丢弃；切集与打开同一套铺黑规则。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackControllerOpenHandoverTest {

    private val engine = FakePlaybackEngine()
    private val progress = FakePlaybackProgressRepository()

    private fun TestScope.controller(): PlaybackController = PlaybackController(
        engine,
        progress,
        CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        nowMillis = { testScheduler.currentTime },
        classifyPlaybackFailure = { null },
    ).also { engine.attachCarrier(it) }
        .also { it.onPicturePlacementFacts(1600, 900, orientationPending = false) }
        .also { engine.layOut(1600, 900) }

    /** 起播第一集并等首帧就绪，作为打开新目标前的旧会话。 */
    private fun TestScope.playingController(
        vararg names: String = arrayOf("a.mkv", "b.mkv"),
    ): PlaybackController {
        val controller = controller()
        open(controller, *names)
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()
        return controller
    }

    @Test
    fun `打开另一个目标先让旧片停止出声`() = runTest {
        val controller = playingController()

        controller.beginOpenHandover()

        // 旧片立即静音，不等新目标就绪，也不动播放列表与加载阶段。
        assertEquals(listOf(true), engine.muteCalls)
        assertEquals(listOf("root/a.mkv"), engine.startedUrls)
    }

    @Test
    fun `打开另一个目标撤掉旧画面并铺静默黑屏`() = runTest {
        val controller = playingController()
        assertTrue(controller.picturePlacement.value.showsPicture)

        controller.beginOpenHandover()

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.quietBlack.value)
        // 旧目标的比例不再挂在屏上：方向按新目标判定。
        assertNull(controller.picturePlacement.value.aspectRatio)
    }

    @Test
    fun `打开交接期间旧目标迟到的就绪不放声不上屏`() = runTest {
        val controller = playingController()
        val oldToken = engine.currentLoadToken

        controller.beginOpenHandover()
        // 旧片还在静音播放，迟到的完成与出帧都不属于新目标。
        engine.reportMediaLoaded(loadToken = oldToken)
        engine.reportFramePresented(loadToken = oldToken)

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.quietBlack.value)
        assertEquals(listOf(true), engine.muteCalls)
    }

    @Test
    fun `旧目标迟到的尺寸上报不改新目标的方向`() = runTest {
        val controller = playingController()
        val oldToken = engine.currentLoadToken

        controller.beginOpenHandover()
        engine.reportVideoSizeChanged(1920, 1080)
        assertNull(controller.picturePlacement.value.aspectRatio)

        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("c.mkv")), mediaFile("c.mkv"))
        engine.reportVideoSizeChanged(1080, 1920)
        engine.reportMediaLoaded()
        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)

        // 旧目标迟到的尺寸在新目标上屏后才到：不采纳，方向不摆回旧比例。
        engine.reportVideoSizeChanged(1920, 1080, loadToken = oldToken)
        assertEquals(1080.0 / 1920.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)
    }

    @Test
    fun `新目标加载期间保持静默黑屏，出画面后才放声`() = runTest {
        val controller = playingController()

        controller.beginOpenHandover()
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("c.mkv")), mediaFile("c.mkv"))

        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.quietBlack.value)
        // loadfile 之后仍保持静音：播放核心处理替换之前旧片不能漏出残音。
        assertEquals(listOf(true), engine.muteCalls)

        // 旧目标迟到的首帧仍不算新目标。
        engine.reportFirstFrameReady(loadToken = engine.currentLoadToken - 1)
        assertFalse(controller.picturePlacement.value.showsPicture)

        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.quietBlack.value)
        assertEquals(listOf(true, false), engine.muteCalls)
    }

    @Test
    fun `打开交接时旧会话仍在首次加载，旧目标就绪被丢弃`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")

        controller.beginOpenHandover()
        assertEquals(listOf(true), engine.muteCalls)

        // 旧目标迟到的完成既不上屏也不放声。
        engine.reportMediaLoaded()
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertEquals(listOf(true), engine.muteCalls)

        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("b.mkv")), mediaFile("b.mkv"))
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        assertEquals(listOf(true, false), engine.muteCalls)
        assertTrue(controller.picturePlacement.value.showsPicture)
    }

    @Test
    fun `打开交接时旧会话仍在切集，旧目标就绪被丢弃`() = runTest {
        val controller = playingController()
        controller.next()
        val switchToken = engine.currentLoadToken

        controller.beginOpenHandover()
        engine.reportMediaLoaded(loadToken = switchToken)
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertEquals(listOf(true), engine.muteCalls)

        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("d.mkv")), mediaFile("d.mkv"))
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        assertEquals(listOf(true, false), engine.muteCalls)
        assertTrue(controller.picturePlacement.value.showsPicture)
    }

    @Test
    fun `打开交接时旧会话仍在恢复原片，新目标能接管并放声`() = runTest {
        val controller = playingController()
        controller.next()
        // 两次失败后回退原片，进入恢复原片阶段。
        engine.reportPlaybackFailed()
        engine.reportPlaybackFailed()
        assertEquals(PlaybackState.Paused, controller.state.value)

        controller.beginOpenHandover()
        assertEquals(listOf(true), engine.muteCalls)

        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("e.mkv")), mediaFile("e.mkv"))
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        assertEquals(listOf(true, false), engine.muteCalls)
        assertTrue(controller.picturePlacement.value.showsPicture)
    }

    @Test
    fun `打开后首次加载失败，重发成功仍能放声`() = runTest {
        val controller = playingController()
        controller.beginOpenHandover()
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("c.mkv")), mediaFile("c.mkv"))
        val firstToken = engine.currentLoadToken

        engine.reportPlaybackFailed()

        // 重发沿用同一代际，只换这次引擎加载的令牌。
        assertNotEquals(firstToken, engine.currentLoadToken)
        assertEquals(listOf("root/a.mkv", "root/c.mkv", "root/c.mkv"), engine.startedUrls)
        assertEquals(listOf(true), engine.muteCalls)

        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        assertEquals(listOf(true, false), engine.muteCalls)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertEquals(PlaybackState.Playing, controller.state.value)
    }

    @Test
    fun `打开交接期间改目标不留静音与黑屏`() = runTest {
        val controller = playingController()

        controller.beginOpenHandover()
        // 交接还没落地就选下一集：切集接管，交接的静音随旧代际作废。
        controller.next()

        assertEquals(listOf(true, false), engine.muteCalls)

        // 切集接管后是一次新的加载：比例按它自己的尺寸上报来，不沿用交接前的那个。
        engine.reportVideoSizeChanged(1920, 1080)
        engine.reportMediaLoaded()

        assertEquals(PlaybackState.Playing, controller.state.value)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.quietBlack.value)
    }

    @Test
    fun `取消切集不留静音与静默黑屏`() = runTest {
        val controller = playingController()
        controller.next()

        assertTrue(controller.cancelSwitch())

        // 取消后回到恢复原片：按黑底等原片自己的帧，这段黑屏照常显示缓冲提示。
        assertTrue(engine.muteCalls.isEmpty())
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.quietBlack.value)
    }

    @Test
    fun `交接期间停止会话不留静音`() = runTest {
        val controller = playingController()

        controller.beginOpenHandover()
        controller.stop()

        assertEquals(listOf(true, false), engine.muteCalls)
        assertEquals(PlaybackState.Idle, controller.state.value)
    }

    @Test
    fun `交接期间播完且不连播时结束会话并撤回静音`() = runTest {
        val controller = playingController()
        controller.beginOpenHandover()
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("c.mkv")), mediaFile("c.mkv"))
        engine.reportMediaLoaded()
        controller.setAutoPlayNext(false)

        engine.reportPlaybackEnded()

        assertEquals(listOf(true, false), engine.muteCalls)
        assertEquals(PlaybackState.Ended, controller.state.value)
    }

    @Test
    fun `打开的目标两次失败后结束会话并撤回静音`() = runTest {
        val controller = playingController()
        controller.beginOpenHandover()
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, listOf(mediaFile("c.mkv")), mediaFile("c.mkv"))

        engine.reportPlaybackFailed()
        engine.reportPlaybackFailed()

        assertEquals(listOf(true, false), engine.muteCalls)
        assertEquals(PlaybackState.Ended, controller.state.value)
        assertTrue(controller.playbackFailed.value)
    }

    @Test
    fun `取消打开交接后回到交接前的画面与出声`() = runTest {
        val controller = playingController()

        controller.beginOpenHandover()
        controller.cancelOpenHandover()

        assertEquals(listOf(true, false), engine.muteCalls)
        // 画面按交接前的帧状态恢复，不依赖下一帧。
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertFalse(controller.quietBlack.value)
        assertEquals(1920.0 / 1080.0, controller.picturePlacement.value.aspectRatio!!, 0.0001)
        assertEquals(0, engine.awaitFramePresentationCalls)
    }

    @Test
    fun `切集与打开同一套铺黑规则`() = runTest {
        val controller = playingController()

        controller.next()

        // 切集撤掉屏上旧画面、铺黑等目标自己的帧；这段黑屏不显示缓冲提示，比例按新目标判定。
        assertFalse(controller.picturePlacement.value.showsPicture)
        assertTrue(controller.quietBlack.value)
        assertNull(controller.picturePlacement.value.aspectRatio)
    }

    @Test
    fun `预览静音与交接静音互不代管`() = runTest {
        val controller = playingController()
        engine.reportPositionChanged(60_000, 600_000)

        // 预览先静音，随后打开另一个目标：两条来源叠加，命令仍只有一次。
        controller.updateSeekPreview(requestSeek = true, positionMillis = 70_000)
        controller.beginOpenHandover()
        assertEquals(listOf(true), engine.muteCalls)

        // 预览收尾只撤自己那一份，不能替交接给旧片放声。
        controller.commitSeekPreview()
        engine.reportFirstFrameReady()
        assertEquals(listOf(true), engine.muteCalls)

        controller.cancelOpenHandover()
        assertEquals(listOf(true, false), engine.muteCalls)
    }

    @Test
    fun `打开目标不在列表时不接受并撤回交接`() = runTest {
        val controller = playingController()
        val oldToken = engine.currentLoadToken

        controller.beginOpenHandover()
        val accepted = controller.openPlaylist(
            files = listOf(mediaFile("a.mkv")),
            current = mediaFile("b.mkv"),
            generation = 9,
        )

        assertFalse(accepted)
        // 旧目标恢复出声与画面，不静默起播一个不在列表里的目标。
        assertEquals(listOf(true, false), engine.muteCalls)
        assertTrue(controller.picturePlacement.value.showsPicture)
        assertEquals(oldToken, engine.currentLoadToken)
    }

    @Test
    fun `首次加载失败事件带入口代际`() = runTest {
        val controller = controller()
        val failures = mutableListOf<PlaybackFailure>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.playbackFailures.collect { failures += it }
        }

        controller.beginOpenHandover()
        controller.openPlaylist(
            files = listOf(mediaFile("c.mkv")),
            current = mediaFile("c.mkv"),
            generation = 7,
        )
        // 第一次失败触发重发，第二次失败才收尾并上报。
        engine.reportPlaybackFailed()
        engine.reportPlaybackFailed()

        assertEquals(1, failures.size)
        assertEquals(7, failures.single().generation)
        assertTrue(failures.single().firstLoad)
    }

    @Test
    fun `后续播放失败不是首次加载失败`() = runTest {
        val controller = controller()
        val failures = mutableListOf<PlaybackFailure>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.playbackFailures.collect { failures += it }
        }

        controller.beginOpenHandover()
        controller.openPlaylist(
            files = listOf(mediaFile("c.mkv")),
            current = mediaFile("c.mkv"),
            generation = 7,
        )
        engine.reportMediaLoaded()
        engine.reportPlaybackFailed()

        assertEquals(1, failures.size)
        assertEquals(7, failures.single().generation)
        assertFalse(failures.single().firstLoad)
    }

    @Test
    fun `撤销交接后旧会话不再算片尾`() = runTest {
        val controller = playingController()
        val oldToken = engine.currentLoadToken
        controller.beginOpenHandover()
        engine.reportPlaybackEnded(loadToken = oldToken)
        assertTrue(controller.atEpisodeEnd)

        controller.cancelOpenHandover()

        assertFalse(controller.atEpisodeEnd)
    }

    @Test
    fun `旧会话首次加载中开始交接，其结束事件不算片尾`() = runTest {
        val controller = controller()
        open(controller, "a.mkv")
        val initialToken = engine.currentLoadToken
        controller.beginOpenHandover()

        engine.reportPlaybackEnded(loadToken = initialToken)

        assertFalse(controller.atEpisodeEnd)
    }

    @Test
    fun `旧会话切集中开始交接，其结束事件不算片尾`() = runTest {
        val controller = playingController()
        controller.next()
        val switchToken = engine.currentLoadToken
        controller.beginOpenHandover()

        engine.reportPlaybackEnded(loadToken = switchToken)

        assertFalse(controller.atEpisodeEnd)
    }

    private fun mediaFile(name: String): MediaFile = MediaFile(name = name, location = "root/${name}")

    private fun open(controller: PlaybackController, vararg names: String) {
        val files = names.map { mediaFile(it) }
        controller.openPlaylistForTest(TEST_ENTRY_GENERATION, files, files.first())
    }
}
