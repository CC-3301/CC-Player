package com.cc3301.ccplayer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.cc3301.ccplayer.ui.theme.AppColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLayoutTest {

    @Test
    fun `播放列表当前项高亮左贴边、右侧保留 4dp`() {
        assertEquals(0.dp, PlayerPlaylistHighlightStartInset)
        assertEquals(4.dp, PlayerPlaylistHighlightEndInset)

        val bounds = playlistHighlightBounds(
            rowWidthPx = 1000f,
            startInsetPx = 0f,
            endInsetPx = 4f,
        )

        assertEquals(0f, bounds.start, TOLERANCE)
        assertEquals(996f, bounds.end, TOLERANCE)
    }

    @Test
    fun `行宽不足两侧内缩时高亮两端重合`() {
        val bounds = playlistHighlightBounds(
            rowWidthPx = 6f,
            startInsetPx = 4f,
            endInsetPx = 4f,
        )

        assertEquals(3f, bounds.start, TOLERANCE)
        assertEquals(3f, bounds.end, TOLERANCE)
    }

    @Test
    fun `横屏抽屉占右半屏、竖屏占下半屏`() {
        assertEquals(
            PlaylistDrawerPlacement.RightHalf,
            playlistDrawerPlacement(containerWidth = 2_000f, containerHeight = 1_000f),
        )
        assertEquals(
            PlaylistDrawerPlacement.BottomHalf,
            playlistDrawerPlacement(containerWidth = 1_000f, containerHeight = 2_000f),
        )
    }

    @Test
    fun `宽高相等时按竖屏处理`() {
        assertEquals(
            PlaylistDrawerPlacement.BottomHalf,
            playlistDrawerPlacement(containerWidth = 1_000f, containerHeight = 1_000f),
        )
    }

    @Test
    fun `按压反馈映射：交互控件有涟漪、锁屏与面板外层无涟漪`() {
        val withRipple = PlayerPressTarget.values()
            .filter { playerPressFeedbackEnabled(it) }
            .toSet()
        val withoutRipple = PlayerPressTarget.values()
            .filterNot { playerPressFeedbackEnabled(it) }
            .toSet()

        assertEquals(
            setOf(
                PlayerPressTarget.IconButton,
                PlayerPressTarget.MorePanelRow,
                PlayerPressTarget.AutoPlayNextRow,
                PlayerPressTarget.TextButton,
                PlayerPressTarget.PlaylistRow,
                PlayerPressTarget.SubtitleRow,
            ),
            withRipple,
        )
        assertEquals(
            setOf(
                PlayerPressTarget.LockLayer,
                PlayerPressTarget.OutsideDismissLayer,
            ),
            withoutRipple,
        )
    }

    @Test
    fun `被拦下的控件与无反馈区域不显示按压反馈`() {
        PlayerPressTarget.values().forEach { target ->
            assertFalse(playerPressFeedbackShown(target, enabled = false))
        }

        assertTrue(playerPressFeedbackShown(PlayerPressTarget.IconButton, enabled = true))
        assertTrue(playerPressFeedbackShown(PlayerPressTarget.PlaylistRow, enabled = true))
        assertFalse(playerPressFeedbackShown(PlayerPressTarget.LockLayer, enabled = true))
        assertFalse(playerPressFeedbackShown(PlayerPressTarget.OutsideDismissLayer, enabled = true))
    }

    private companion object {
        const val TOLERANCE = 0.001f
    }
}
