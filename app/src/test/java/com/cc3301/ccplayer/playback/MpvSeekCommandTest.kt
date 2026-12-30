package com.cc3301.ccplayer.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class MpvSeekCommandTest {

    @Test
    fun `绝对跳转命令取关键帧落点`() {
        assertArrayEquals(
            arrayOf("seek", "90.500", "absolute+keyframes"),
            keyframeSeekCommand(90_500),
        )
    }
}
