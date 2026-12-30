package com.cc3301.ccplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekPositionMotionTest {

    private fun SeekPositionMotion.frameAt(
        timeMillis: Long,
        positionMillis: Long,
        durationMillis: Long,
        playing: Boolean,
        overlayMillis: Long? = null,
    ) = frame(timeMillis * 1_000_000L, positionMillis, durationMillis, playing, overlayMillis)

    @Test
    fun `播放中报告逐帧到来时显示平滑跟上`() {
        val motion = SeekPositionMotion()
        assertEquals(1_000L, motion.frameAt(0, 1_000, 10_000, playing = true))
        var shown = 1_000L
        for (frame in 1..60) {
            shown = motion.frameAt(frame * 16L, 1_000 + frame * 16L, 10_000, playing = true)
        }
        assertTrue("显示应跟上报告位置且落后不超过约一个时间常数: $shown", shown in 1_880L..1_960L)
    }

    @Test
    fun `位置报告停顿时外推不超过上限`() {
        val motion = SeekPositionMotion()
        motion.frameAt(0, 1_000, 10_000, playing = true)
        var shown = 1_000L
        for (frame in 1..180) {
            shown = motion.frameAt(frame * 16L, 1_000, 10_000, playing = true)
        }
        val cap = 1_000L + SEEK_POSITION_MAX_EXTRAPOLATION_MILLIS.toLong()
        assertTrue("停顿时应停在最近报告附近，不按墙钟超前: $shown", shown in (cap - 100)..cap)
    }

    @Test
    fun `新报告的小偏差不瞬切`() {
        val motion = SeekPositionMotion()
        motion.frameAt(0, 1_000, 10_000, playing = true)
        val shown = motion.frameAt(16, 1_030, 10_000, playing = true)
        assertTrue("应平滑靠近而不是直接等于报告值: $shown", shown in 1_001L..1_029L)
    }

    @Test
    fun `落定回跳用缓动走向关键帧`() {
        val motion = SeekPositionMotion()
        assertEquals(
            29_248L,
            motion.frameAt(0, 29_248, 120_000, playing = true, overlayMillis = 29_248),
        )
        val first = motion.frameAt(16, 25_517, 120_000, playing = true)
        assertTrue("第一帧不能直接跳到落点: $first", first in 26_000L..29_000L)
        var shown = first
        for (frame in 2..21) {
            shown = motion.frameAt(frame * 16L, 25_517, 120_000, playing = true)
        }
        assertTrue("约 200ms 后应接近落点: $shown", shown in 25_517L..25_900L)
    }

    @Test
    fun `暂停不累计时间、恢复不把暂停时长算进去`() {
        val motion = SeekPositionMotion()
        motion.frameAt(0, 5_000, 60_000, playing = true)
        motion.frameAt(16, 5_000, 60_000, playing = true)
        motion.frameAt(32, 5_000, 60_000, playing = true)
        var shown = 5_000L
        for (frame in 3..20) {
            shown = motion.frameAt(frame * 16L, 5_000, 60_000, playing = false)
        }
        assertEquals("暂停后应回到报告值", 5_000L, shown)
        val resumed = motion.frameAt(21 * 16L, 5_000, 60_000, playing = true)
        assertTrue("恢复播放不能把暂停的时长算成已播放: $resumed", resumed in 5_000L..5_100L)
    }

    @Test
    fun `覆盖值直接跟手，撤掉后从当前值缓动`() {
        val motion = SeekPositionMotion()
        motion.frameAt(0, 1_000, 10_000, playing = true)
        assertEquals(5_500L, motion.frameAt(16, 1_000, 10_000, playing = true, overlayMillis = 5_500))
        val after = motion.frameAt(32, 1_000, 10_000, playing = true)
        assertTrue("覆盖值撤掉后从当前显示值缓动，不瞬切: $after", after in 1_001L..5_499L)
    }

    @Test
    fun `显示值不超过总时长`() {
        val motion = SeekPositionMotion()
        motion.frameAt(0, 1_000, 1_000, playing = true)
        var shown = 1_000L
        for (frame in 1..30) {
            shown = motion.frameAt(frame * 16L, 1_000, 1_000, playing = true)
        }
        assertEquals(1_000L, shown)
    }
}
