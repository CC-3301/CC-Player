package com.cc3301.ccplayer

import android.content.pm.ActivityInfo
import com.cc3301.ccplayer.library.testVideo
import com.cc3301.ccplayer.network.SourceProtocol
import com.cc3301.ccplayer.playback.PlaybackFailure
import com.cc3301.ccplayer.playback.PlaybackState
import com.cc3301.ccplayer.playback.PicturePlacement
import com.cc3301.ccplayer.settings.OrientationMode
import com.cc3301.ccplayer.ui.AppScreen
import com.cc3301.ccplayer.ui.OpeningHandover
import com.cc3301.ccplayer.ui.ScreenOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放页宿主接线：事实变化只触发对应副作用，规则集中在 module。 */
class PlayerHostEffectsTest {

    private val platform = FakeHostPlatform()
    private val handover = OpeningHandover(nowMillis = { 0L })
    private val effects = PlayerHostEffects(platform = platform, handover = handover)

    private fun sync(facts: PlayerHostFacts, foreground: Boolean = true) {
        effects.sync(facts, foreground = foreground)
    }

    private fun facts(
        playerVisible: Boolean = false,
        playbackState: PlaybackState = PlaybackState.Idle,
        picturePlacement: PicturePlacement = PicturePlacement(),
        frameDiscards: Long = 0L,
        viewportGeometrySets: Long = 0L,
        orientationMode: OrientationMode = OrientationMode.FollowVideo,
        currentMedia: com.cc3301.ccplayer.library.MediaFile? = null,
        targetHasVideo: Boolean = true,
        screen: AppScreen = AppScreen.Home,
        sourcesProtocol: SourceProtocol = SourceProtocol.Local,
        coldStartPending: Boolean = false,
    ) = PlayerHostFacts(
        playerVisible = playerVisible,
        playbackState = playbackState,
        picturePlacement = picturePlacement,
        frameDiscards = frameDiscards,
        viewportGeometrySets = viewportGeometrySets,
        orientationMode = orientationMode,
        videoAspectRatio = effects.orientation.videoAspectRatio,
        rotationOverride = effects.orientation.override,
        currentMedia = currentMedia,
        targetHasVideo = targetHasVideo,
        navigation = PlayerHostNavigation(screen, sourcesProtocol, coldStartPending),
    )

    @Test
    fun `首次同步执行各副作用一次`() {
        sync(facts())

        assertEquals(1, platform.count("immersive=false"))
        assertEquals(1, platform.count("log:导航: Home"))
        assertEquals(1, platform.count("discardCarrierFrame"))
        assertEquals(1, platform.count("hideUntilNextFrame"))
    }

    @Test
    fun `事实未变时不重复下发`() {
        val current = facts()
        sync(current)
        val callsBefore = platform.calls.toList()

        sync(current)

        assertEquals(callsBefore, platform.calls)
    }

    @Test
    fun `目标方向未变时既不重写方向日志也不重复下发`() {
        sync(facts(playerVisible = true, orientationMode = OrientationMode.Portrait))
        val orientationsAfterFirst = platform.setOrientationCalls
        platform.calls.clear()

        // 目标条目变化让方向重算，但算出的目标档位没变：不下发，不写日志。
        sync(
            facts(
                playerVisible = true,
                orientationMode = OrientationMode.Portrait,
                currentMedia = testVideo("next.mp4", "content://root/next.mp4"),
            ),
        )

        assertFalse(platform.calls.any { it.startsWith("log:方向判定:") })
        assertEquals(orientationsAfterFirst, platform.setOrientationCalls)
    }

    @Test
    fun `进入播放页触发沉浸与导航日志并重算方向`() {
        sync(facts())
        platform.calls.clear()

        sync(facts(playerVisible = true, orientationMode = OrientationMode.Portrait))

        assertTrue(platform.calls.contains("immersive=true"))
        assertTrue(platform.calls.contains("log:导航: 播放页"))
        assertTrue(platform.calls.any { it.startsWith("log:方向判定: 模式=Portrait") })
        assertEquals(1, platform.setOrientationCalls)
    }

    @Test
    fun `冷启动判定未完成时不写导航日志`() {
        sync(facts(coldStartPending = true))
        assertFalse(platform.calls.any { it.startsWith("log:导航:") })

        sync(facts(coldStartPending = false))
        assertTrue(platform.calls.contains("log:导航: Home"))
    }

    @Test
    fun `播放状态切换时更新常亮`() {
        sync(facts(playerVisible = true, playbackState = PlaybackState.Idle))
        platform.calls.clear()

        sync(facts(playerVisible = true, playbackState = PlaybackState.Playing))

        assertEquals(listOf("keepOn=true"), platform.calls)
    }

    @Test
    fun `退后台时后台播放关闭或暂停才丢弃，加载中先记待丢弃`() {
        effects.onLeftForeground(backgroundPlaybackOff = true, state = PlaybackState.Playing)
        assertEquals(1, platform.count("discardStaleSources"))

        platform.calls.clear()
        effects.onLeftForeground(backgroundPlaybackOff = false, state = PlaybackState.Paused)
        assertEquals(1, platform.count("discardStaleSources"))

        platform.calls.clear()
        effects.onLeftForeground(backgroundPlaybackOff = true, state = PlaybackState.Loading)
        assertEquals(0, platform.count("discardStaleSources"))

        effects.onReturnedToForeground()
        assertEquals(1, platform.count("discardStaleSources"))
    }

    @Test
    fun `加载结束且在后台时补做待丢弃`() {
        sync(facts(playbackState = PlaybackState.Loading), foreground = false)
        effects.onLeftForeground(backgroundPlaybackOff = true, state = PlaybackState.Loading)
        platform.calls.clear()

        sync(facts(playbackState = PlaybackState.Paused), foreground = false)

        assertEquals(1, platform.count("discardStaleSources"))
    }

    @Test
    fun `前台状态交由调用方触发常亮更新`() {
        effects.updateKeepScreenOn(foreground = true, playerVisible = true, state = PlaybackState.Playing)
        effects.updateKeepScreenOn(foreground = false, playerVisible = true, state = PlaybackState.Playing)

        assertEquals(listOf("keepOn=true", "keepOn=false"), platform.calls)
    }

    @Test
    fun `画面比例变化记入会话比例并重算方向`() {
        sync(facts(playerVisible = true, picturePlacement = PicturePlacement(aspectRatio = 16.0 / 9.0)))

        assertEquals(16.0 / 9.0, effects.orientation.videoAspectRatio)
        assertTrue(platform.calls.any { it.startsWith("log:方向判定: 模式=FollowVideo") })
    }

    @Test
    fun `后台切集后比例未知不拿上一集比例先转屏`() {
        // 上一集横向：会话记下 16:9 并先按它转横屏。
        sync(
            facts(
                playerVisible = true,
                picturePlacement = PicturePlacement(showsPicture = true, aspectRatio = 16.0 / 9.0),
            ),
        )
        assertEquals(16.0 / 9.0, effects.orientation.videoAspectRatio)

        // 后台切集：离开播放页回浏览，屏上旧画面撤掉，新目标比例还没上报。
        sync(facts(playerVisible = false))
        // 回到播放页：比例未知就锁住当前方向，不拿上一集的旧比例先转屏。
        platform.calls.clear()
        sync(facts(playerVisible = true))
        assertTrue(platform.calls.any { it.startsWith("log:方向判定: 模式=FollowVideo 比例=null") })
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LOCKED, platform.requestedOrientation)

        // 新目标真实比例到达才重算方向。
        sync(
            facts(
                playerVisible = true,
                picturePlacement = PicturePlacement(showsPicture = true, aspectRatio = 4.0 / 3.0),
            ),
        )
        assertEquals(4.0 / 3.0, effects.orientation.videoAspectRatio)
        assertTrue(platform.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_LOCKED)
    }

    @Test
    fun `加载失败只对当前入口代际的首次加载退回`() {
        val generation = handover.begin(preparing = true)
        effects.onPlaybackFailure(PlaybackFailure(generation = generation + 1, firstLoad = true))
        assertEquals(1, platform.count("showPlaybackFailed"))
        assertEquals(0, platform.count("closePlayer"))

        effects.onPlaybackFailure(PlaybackFailure(generation = generation, firstLoad = false))
        assertEquals(2, platform.count("showPlaybackFailed"))
        assertEquals(0, platform.count("closePlayer"))

        effects.onPlaybackFailure(PlaybackFailure(generation = generation, firstLoad = true))
        assertEquals(3, platform.count("showPlaybackFailed"))
        assertEquals(1, platform.count("closePlayer"))
    }

    @Test
    fun `转屏覆盖与离开播放页恢复系统栏和方向`() {
        sync(facts(playerVisible = true, picturePlacement = PicturePlacement(aspectRatio = 16.0 / 9.0)))
        effects.toggleRotation(ScreenOrientation.Portrait)
        assertEquals(ScreenOrientation.Landscape, effects.orientation.override)

        platform.calls.clear()
        effects.restoreBrowserChrome()

        assertNull(effects.orientation.override)
        assertTrue(platform.calls.contains("immersive=false"))
        assertTrue(platform.calls.any { it.startsWith("log:方向判定: 模式=null") })
    }

    @Test
    fun `新会话开始时清掉转屏结果与比例`() {
        sync(facts(playerVisible = true, picturePlacement = PicturePlacement(aspectRatio = 16.0 / 9.0)))
        effects.toggleRotation(ScreenOrientation.Portrait)

        effects.beginPlayback()

        assertNull(effects.orientation.override)
        assertNull(effects.orientation.videoAspectRatio)
    }

    @Test
    fun `条目类型与加载开始影响方向判定的无视频事实`() {
        effects.onEntryChosen(entryIsVideo = false)
        sync(facts(playerVisible = true, orientationMode = OrientationMode.FollowVideo))
        assertTrue(platform.calls.any { it.contains("无视频=true") })

        platform.calls.clear()
        effects.onOpeningPrepared()
        sync(facts(playerVisible = true, orientationMode = OrientationMode.Portrait))
        assertTrue(platform.calls.any { it.contains("无视频=false") })
    }

    @Test
    fun `封面只取播放页里可见的纯音频目标，换目标才清空`() {
        val audio = testVideo("song.mp3", "content://root/song.mp3")
        val video = testVideo("episode.mkv", "content://root/episode.mkv")

        assertNull(playerCoverTarget(video, playerVisible = true, producedLocation = null))
        assertNull(playerCoverTarget(audio, playerVisible = false, producedLocation = null))

        val first = playerCoverTarget(audio, playerVisible = true, producedLocation = null)
        assertEquals(audio, first?.media)
        assertTrue(first?.clearPrevious == true)

        val same = playerCoverTarget(audio, playerVisible = true, producedLocation = audio.location)
        assertFalse(same?.clearPrevious == true)

        val another = testVideo("next.mp3", "content://root/next.mp3")
        assertTrue(playerCoverTarget(another, playerVisible = true, producedLocation = audio.location)?.clearPrevious == true)
    }

    @Test
    fun `进入小窗退出沉浸、释放常亮且不下发方向与重建视口`() {
        sync(facts(playerVisible = true, playbackState = PlaybackState.Playing))
        platform.calls.clear()
        val orientationBefore = platform.setOrientationCalls

        effects.setPictureInPicture(true)
        effects.updateKeepScreenOn(foreground = true, playerVisible = true, state = PlaybackState.Playing)

        assertEquals(1, platform.count("immersive=false"))
        assertEquals(1, platform.count("keepOn=false"))
        assertEquals(orientationBefore, platform.setOrientationCalls)
        assertEquals(0, platform.count("discardCarrierFrame"))
        assertEquals(0, platform.count("hideUntilNextFrame"))
    }

    @Test
    fun `小窗期间画面比例与播放状态变化都不下发方向也不打开常亮`() {
        sync(facts(playerVisible = true, playbackState = PlaybackState.Playing))
        effects.setPictureInPicture(true)
        effects.updateKeepScreenOn(foreground = true, playerVisible = true, state = PlaybackState.Playing)
        platform.calls.clear()
        val orientationBefore = platform.setOrientationCalls

        sync(
            facts(
                playerVisible = true,
                playbackState = PlaybackState.Loading,
                picturePlacement = PicturePlacement(
                    containerWidth = 100f,
                    containerHeight = 100f,
                    showsPicture = true,
                    aspectRatio = 16.0 / 9.0,
                ),
            ),
        )

        assertEquals(orientationBefore, platform.setOrientationCalls)
        assertEquals(0, platform.count("keepOn=true"))
        assertEquals(0, platform.count("discardCarrierFrame"))
        assertEquals(0, platform.count("hideUntilNextFrame"))
    }

    @Test
    fun `退出小窗恢复沉浸与常亮且不下发方向与重建视口`() {
        sync(facts(playerVisible = true, playbackState = PlaybackState.Playing))
        effects.setPictureInPicture(true)
        effects.updateKeepScreenOn(foreground = true, playerVisible = true, state = PlaybackState.Playing)
        platform.calls.clear()
        val orientationBefore = platform.setOrientationCalls

        effects.setPictureInPicture(false)
        effects.updateKeepScreenOn(foreground = true, playerVisible = true, state = PlaybackState.Playing)

        assertEquals(1, platform.count("immersive=true"))
        assertEquals(1, platform.count("keepOn=true"))
        assertEquals(orientationBefore, platform.setOrientationCalls)
        assertEquals(0, platform.count("hideUntilNextFrame"))
    }

    @Test
    fun `小窗期间离开播放页仍把方向交回系统且不再恢复沉浸`() {
        sync(
            facts(
                playerVisible = true,
                playbackState = PlaybackState.Playing,
                picturePlacement = PicturePlacement(aspectRatio = 16.0 / 9.0),
            ),
        )
        effects.setPictureInPicture(true)
        platform.calls.clear()

        effects.restoreBrowserChrome()

        assertTrue(platform.calls.any { it.startsWith("log:方向判定: 模式=null") })
        assertEquals(-1, platform.requestedOrientation)

        platform.calls.clear()
        effects.setPictureInPicture(false)
        effects.updateKeepScreenOn(foreground = true, playerVisible = false, state = PlaybackState.Playing)
        assertEquals(0, platform.count("immersive=true"))
        assertEquals(0, platform.count("keepOn=true"))
    }
}

private class FakeHostPlatform : PlayerHostPlatform {
    val calls = mutableListOf<String>()
    override var requestedOrientation: Int = -1
        private set
    var setOrientationCalls = 0
        private set

    override fun setRequestedOrientation(orientation: Int) {
        setOrientationCalls++
        requestedOrientation = orientation
        calls += "orientation=$orientation"
    }

    override fun setKeepScreenOn(keepOn: Boolean) {
        calls += "keepOn=$keepOn"
    }

    override fun setImmersive(immersive: Boolean) {
        calls += "immersive=$immersive"
    }

    override fun log(message: String) {
        calls += "log:$message"
    }

    override fun discardStaleSources(): Boolean {
        calls += "discardStaleSources"
        return true
    }

    override fun discardCarrierFrame() {
        calls += "discardCarrierFrame"
    }

    override fun hideUntilNextFrame() {
        calls += "hideUntilNextFrame"
    }

    override fun showPlaybackFailed() {
        calls += "showPlaybackFailed"
    }

    override fun closePlayer() {
        calls += "closePlayer"
    }

    fun count(value: String): Int = calls.count { it == value }
}
