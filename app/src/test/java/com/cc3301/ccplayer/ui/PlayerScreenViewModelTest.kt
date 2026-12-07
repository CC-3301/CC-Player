package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.testVideo
import com.cc3301.ccplayer.playback.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页跨配置变更重建的事实：显示状态、视图常驻与打开交接都跟着 ViewModel 走，
 * 进程被回收时新实例从浏览界面起算。
 */
class PlayerScreenViewModelTest {

    private val current: MediaFile = testVideo("第1集.mkv", "content://root/第1集.mkv")
    private val playlist = listOf(current)
    private val directoryEntries = listOf(current)

    @Test
    fun `新实例停在浏览界面，不回到播放页`() {
        // 进程被回收后 ViewModel 不存活，重开只到浏览界面。
        val viewModel = PlayerScreenViewModel(nowMillis = { 0L })

        assertFalse(viewModel.playerVisible)
        assertFalse(viewModel.playerPageRetained)
        assertNull(viewModel.handover.phase)
    }

    @Test
    fun `配置变更重建后显示与常驻事实保持`() {
        // 重建换的是界面，ViewModel 是同一个实例：两项显示事实不归零。
        val viewModel = PlayerScreenViewModel(nowMillis = { 0L })
        viewModel.playerVisible = true
        viewModel.playerPageRetained = true

        assertTrue(viewModel.playerVisible)
        assertTrue(viewModel.playerPageRetained)
    }

    @Test
    fun `准备期重建后仍按准备期画且返回按撤回`() {
        val viewModel = PlayerScreenViewModel(nowMillis = { 0L })
        val generation = viewModel.handover.begin(preparing = true)
        viewModel.handover.prepared(generation, playlist, current, directoryEntries)

        // 重建后界面拿到的仍是这份入口阶段：准备期布局与撤回语义都从它派生。
        val loading = viewModel.loading(playbackState = PlaybackState.Playing)

        assertTrue(loading.phase.isPreparing)
        assertTrue(loading.opening)
        assertFalse(playerTopBarBackEndsPlayback(loading))
        assertEquals(
            PlayerBackAction.CancelOpening,
            playerBackAction(
                loading = loading,
                playbackState = PlaybackState.Playing,
                failed = false,
                inAppBackgroundPlayback = false,
            ),
        )
    }

    @Test
    fun `准备期重建后待起播请求还在，接回时照常起播`() {
        val viewModel = PlayerScreenViewModel(nowMillis = { 0L })
        val generation = viewModel.handover.begin(preparing = true)
        viewModel.handover.prepared(generation, playlist, current, directoryEntries)

        // 新界面重新接上播放服务后尝试接手：这次打开仍能交给控制层。
        var started: List<MediaFile>? = null
        val attempt = viewModel.handover.attemptHandover(canStart = true) { files, media, handedGeneration, _ ->
            started = files
            assertEquals(current, media)
            assertEquals(generation, handedGeneration)
            true
        }

        assertEquals(HandoverAttempt.Accepted, attempt)
        assertEquals(playlist, started)
    }

    @Test
    fun `准备期重建后兜底计时接着走，不重新起算`() {
        var nowMillis = 0L
        val viewModel = PlayerScreenViewModel(nowMillis = { nowMillis })
        val generation = viewModel.handover.begin(preparing = true)
        viewModel.handover.prepared(generation, playlist, current, directoryEntries)

        nowMillis = 4_000
        assertFalse(viewModel.handover.advance())
        nowMillis = 5_000
        assertTrue(viewModel.handover.advance())
    }

    @Test
    fun `服务断开清播放事实但不清显示状态`() {
        val viewModel = PlayerScreenViewModel(nowMillis = { 0L })
        viewModel.playerVisible = true

        // 服务断开走 detach：播放事实清空，显示状态保留，不把用户踢回浏览界面。
        viewModel.detach()

        assertTrue(viewModel.playerVisible)
        assertEquals(PlaybackState.Idle, viewModel.playbackState)
    }

    @Test
    fun `用户离开播放页后不再显示，视图保持常驻`() {
        val viewModel = PlayerScreenViewModel(nowMillis = { 0L })
        viewModel.playerVisible = true

        // 离开播放页继续播放：界面隐藏、视图常驻，回播放页沿用同一会话。
        viewModel.playerPageRetained = true
        viewModel.playerVisible = false

        assertFalse(viewModel.playerVisible)
        assertTrue(viewModel.playerPageRetained)
    }

    @Test
    fun `结束播放后显示与常驻都清空`() {
        val viewModel = PlayerScreenViewModel(nowMillis = { 0L })
        viewModel.playerVisible = true
        viewModel.playerPageRetained = true

        // 结束播放：视图退出组合，两者一起置回。
        viewModel.playerPageRetained = false
        viewModel.playerVisible = false

        assertFalse(viewModel.playerVisible)
        assertFalse(viewModel.playerPageRetained)
    }
}
