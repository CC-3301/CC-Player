package com.cc3301.ccplayer.ui

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPointerVisibilityTest {

    private var now = 0L
    private val pointer = PlayerPointerVisibility(elapsedMillis = { now })

    /** 指针静止满三秒隐藏：之后的移动都从隐藏态起算。 */
    private fun hidePointer() {
        now = 3_000L
        pointer.hideIfExpired()
    }

    @Test
    fun `指针静止三秒后隐藏`() {
        now = 2_999L
        pointer.hideIfExpired()
        assertTrue(pointer.visible)

        now = 3_000L
        pointer.hideIfExpired()

        assertFalse(pointer.visible)
        assertEquals(-1L, pointer.millisUntilHide())
    }

    @Test
    fun `隐藏后一移动指针就恢复并重新计时`() {
        hidePointer()

        now = 3_010L
        pointer.onPointerMove(pressed = false)

        assertTrue(pointer.visible)
        assertEquals(3_010L, pointer.lastActivityAtMillis)
    }

    @Test
    fun `按住拖动既不唤出指针也不重置隐藏计时`() {
        hidePointer()

        now = 3_100L
        repeat(5) { pointer.onPointerMove(pressed = true) }

        assertFalse(pointer.visible)
        assertEquals(0L, pointer.lastActivityAtMillis)
    }

    @Test
    fun `可见时按移动重新计时`() {
        now = 1_000L
        pointer.onPointerMove(pressed = false)
        assertEquals(1_000L, pointer.lastActivityAtMillis)

        now = 3_999L
        pointer.hideIfExpired()
        assertTrue(pointer.visible)

        now = 4_000L
        pointer.hideIfExpired()
        assertFalse(pointer.visible)
    }

    @Test
    fun `控制层在场时指针出现并重新计时`() {
        hidePointer()

        pointerFollowsBars(barsPresent = true, pointer = pointer)

        assertTrue(pointer.visible)
        assertEquals(3_000L, pointer.lastActivityAtMillis)
    }

    @Test
    fun `控制层隐藏后指针立刻隐藏，随后移动即恢复`() {
        pointerFollowsBars(barsPresent = false, pointer = pointer)
        assertFalse(pointer.visible)

        now = 100L
        pointer.onPointerMove(pressed = false)

        assertTrue(pointer.visible)
        assertEquals(100L, pointer.lastActivityAtMillis)
    }

    @Test
    fun `指针隐藏后重新唤起，计时循环仍会再次隐藏`() = runTest {
        val looped = PlayerPointerVisibility(elapsedMillis = { testScheduler.currentTime })
        val visibleSignal = Channel<Unit>(Channel.UNLIMITED)
        val loop = launch {
            runPointerAutoHide(
                pointer = looped,
                awaitVisible = { visibleSignal.receive() },
                delayMillis = { delay(it) },
            )
        }

        // 第一次出现后静止满 3 秒隐藏。
        visibleSignal.trySend(Unit)
        advanceTimeBy(2_999L)
        runCurrent()
        assertTrue(looped.visible)
        advanceTimeBy(1L)
        runCurrent()
        assertFalse(looped.visible)

        // 隐藏 16 毫秒后再次移动：指针出现，并从此刻重新计时。
        advanceTimeBy(16L)
        looped.onPointerMove(pressed = false)
        visibleSignal.trySend(Unit)
        runCurrent()
        assertTrue(looped.visible)
        advanceTimeBy(3_000L)
        runCurrent()
        assertFalse(looped.visible)

        loop.cancel()
    }

    @Test
    fun `隐藏后触摸移动不唤出指针`() {
        hidePointer()
        now = 3_100L
        pointer.onPointerMove(pressed = false, mouse = false)
        assertFalse(pointer.visible)
        assertEquals(0L, pointer.lastActivityAtMillis)
    }

    @Test
    fun `可见时触摸移动不重置计时`() {
        now = 1_000L
        pointer.onPointerMove(pressed = false)
        pointer.onPointerMove(pressed = false, mouse = false)
        assertEquals(1_000L, pointer.lastActivityAtMillis)
        now = 4_000L
        pointer.hideIfExpired()
        assertFalse(pointer.visible)
    }
}
