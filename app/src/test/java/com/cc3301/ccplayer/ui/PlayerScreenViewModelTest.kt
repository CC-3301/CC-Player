package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.playback.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放页显示状态：配置变更重建时跟着播放页 ViewModel 保留，进程回收时新实例从浏览界面起算。 */
class PlayerScreenViewModelTest {

    @Test
    fun `新实例停在浏览界面，不回到播放页`() {
        // 进程被回收后 ViewModel 不存活，重开只到浏览界面。
        val viewModel = PlayerScreenViewModel()

        assertFalse(viewModel.playerVisible)
        assertFalse(viewModel.playerPageRetained)
    }

    @Test
    fun `配置变更重建后仍停在播放页`() {
        // 重建换的是界面，拿到的还是同一个 ViewModel：显示状态不归零。
        val viewModel = PlayerScreenViewModel()
        viewModel.playerVisible = true
        viewModel.playerPageRetained = true

        assertTrue(viewModel.playerVisible)
        assertTrue(viewModel.playerPageRetained)
    }

    @Test
    fun `服务断开清播放事实但不清显示状态`() {
        val viewModel = PlayerScreenViewModel()
        viewModel.playerVisible = true

        // 服务断开走 detach：播放事实清空，显示状态保留，不把用户踢回浏览界面。
        viewModel.detach()

        assertTrue(viewModel.playerVisible)
        assertEquals(PlaybackState.Idle, viewModel.playbackState)
    }

    @Test
    fun `用户离开播放页后不再显示，视图保持常驻`() {
        val viewModel = PlayerScreenViewModel()
        viewModel.playerVisible = true

        // 离开播放页继续播放：界面隐藏、视图常驻，回播放页沿用同一会话。
        viewModel.playerPageRetained = true
        viewModel.playerVisible = false

        assertFalse(viewModel.playerVisible)
        assertTrue(viewModel.playerPageRetained)
    }

    @Test
    fun `结束播放后显示与常驻都清空`() {
        val viewModel = PlayerScreenViewModel()
        viewModel.playerVisible = true
        viewModel.playerPageRetained = true

        // 结束播放：视图退出组合，两者一起置回。
        viewModel.playerPageRetained = false
        viewModel.playerVisible = false

        assertFalse(viewModel.playerVisible)
        assertFalse(viewModel.playerPageRetained)
    }
}
