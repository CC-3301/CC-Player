package com.cc3301.ccplayer.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewEntryStateTest {

    private var now = 1_000L

    private val states = PreviewEntryStates(limit = 2, clock = { now })

    @Test
    fun `失败累计已试次数并记下阶段`() {
        val state = states.stateFor("a")

        assertEquals(1, state.fail(PreviewFailureStage.Read))
        assertEquals(2, state.fail(PreviewFailureStage.Decode))

        assertEquals(2, state.attempts)
        assertEquals(PreviewEntryResult.Failed(PreviewFailureStage.Decode), state.result)
    }

    @Test
    fun `出图后失败计数与预取抑制一起清零`() {
        val state = states.stateFor("a")
        state.fail(PreviewFailureStage.Read)
        state.suppressPrefetch()

        state.succeed()

        assertEquals(0, state.attempts)
        assertEquals(PreviewEntryResult.Image, state.result)
        assertFalse(state.prefetchSuppressed)
    }

    @Test
    fun `新一轮可见订阅把已试次数从零计`() {
        val state = states.stateFor("a")
        state.fail(PreviewFailureStage.Read)
        state.fail(PreviewFailureStage.Read)

        state.resetAttempts()

        assertEquals(0, state.attempts)
        assertEquals("上次结果保留", PreviewEntryResult.Failed(PreviewFailureStage.Read), state.result)
    }

    @Test
    fun `没碰过的条目查询为未碰`() {
        assertEquals(PreviewEntryLookup.Untouched, states.lookup("a"))
    }

    @Test
    fun `碰过的条目查询为有记录`() {
        states.stateFor("a").fail(PreviewFailureStage.Read)

        val recorded = states.lookup("a") as PreviewEntryLookup.Recorded

        assertEquals(1, recorded.state.attempts)
    }

    @Test
    fun `无图记忆到有效期前仍然命中`() {
        states.rememberNoImage("a")

        now += PreviewEntryState.NO_IMAGE_TTL_MILLIS - 1

        assertTrue(states.isNoImageRemembered("a"))
    }

    @Test
    fun `无图记忆过期后不再命中但记录还在`() {
        states.rememberNoImage("a")

        now += PreviewEntryState.NO_IMAGE_TTL_MILLIS

        assertFalse(states.isNoImageRemembered("a"))
        val recorded = states.lookup("a") as PreviewEntryLookup.Recorded
        assertTrue("过期只让无图不再命中，记录按有记录处理", recorded.state.result is PreviewEntryResult.NoImage)
    }

    @Test
    fun `过期后重新记住会重新计时`() {
        states.rememberNoImage("a")
        now += PreviewEntryState.NO_IMAGE_TTL_MILLIS
        assertFalse(states.isNoImageRemembered("a"))

        states.rememberNoImage("a")
        now += PreviewEntryState.NO_IMAGE_TTL_MILLIS - 1

        assertTrue(states.isNoImageRemembered("a"))
    }

    @Test
    fun `清掉无图记忆后不再命中`() {
        states.rememberNoImage("a")

        (states.lookup("a") as PreviewEntryLookup.Recorded).state.forgetNoImage()

        assertFalse(states.isNoImageRemembered("a"))
    }

    @Test
    fun `预取抑制不随无图有效期过期`() {
        states.rememberNoImage("a")
        states.stateFor("a").suppressPrefetch()

        now += 10 * PreviewEntryState.NO_IMAGE_TTL_MILLIS

        assertFalse(states.isNoImageRemembered("a"))
        assertTrue((states.lookup("a") as PreviewEntryLookup.Recorded).state.prefetchSuppressed)
    }

    @Test
    fun `记录满时逐条淘汰最久未用，淘汰的条目查询为已淘汰`() {
        states.stateFor("a").fail(PreviewFailureStage.Read)
        states.stateFor("b").fail(PreviewFailureStage.Read)
        // 用一次 a：最近使用顺序变成 b、a。
        assertEquals(1, (states.lookup("a") as PreviewEntryLookup.Recorded).state.attempts)

        states.stateFor("c").fail(PreviewFailureStage.Read)

        assertEquals("最久未用的 b 被淘汰", PreviewEntryLookup.Evicted, states.lookup("b"))
        assertEquals("其余记录不清空", 1, (states.lookup("a") as PreviewEntryLookup.Recorded).state.attempts)
        assertEquals(1, states.stateFor("c").attempts)
    }

    @Test
    fun `淘汰后重新取用按新记录重新抽帧`() {
        states.stateFor("a")
        states.stateFor("b")
        states.stateFor("c")
        assertEquals(PreviewEntryLookup.Evicted, states.lookup("a"))

        states.stateFor("a")

        val revived = states.lookup("a") as PreviewEntryLookup.Recorded

        assertEquals(0, revived.state.attempts)
    }
}
