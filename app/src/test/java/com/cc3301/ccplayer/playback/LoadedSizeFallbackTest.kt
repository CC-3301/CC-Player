package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 加载完成补报被跳过时的兜底：到期仍没有尺寸上报才按缓存补报一次。 */
class LoadedSizeFallbackTest {

    private var scheduled: (() -> Unit)? = null
    private var cached: VideoDisplaySize? = VideoDisplaySize(960, 540)
    private var reported: Pair<VideoDisplaySize, Int>? = null

    private val fallback = LoadedSizeFallback(
        schedule = { _, task -> scheduled = task },
        onVideoOutput = { task -> task() },
        cachedSize = { cached },
        report = { size, token -> reported = size to token },
    )

    @Test
    fun `到期仍没有尺寸上报时按缓存补报一次`() {
        fallback.arm(7)

        scheduled!!.invoke()

        assertEquals(VideoDisplaySize(960, 540) to 7, reported)
    }

    @Test
    fun `期间已有尺寸上报时不再补报`() {
        fallback.arm(7)
        fallback.onSizeReported(7)

        scheduled!!.invoke()

        assertNull(reported)
    }
}
