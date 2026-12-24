package com.cc3301.ccplayer.streaming

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeHandoffSlotTest {

    private class RecordingHandle : ByteSource {
        override val size: Long = 4L

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = 0

        override fun close() = Unit
    }

    /** 只记录派到关源线程的句柄，不在这里关闭。 */
    private class FakeCloser {
        val dispatched = mutableListOf<ByteSource>()

        fun closeInBackground(source: ByteSource) {
            dispatched += source
        }
    }

    private val closer = FakeCloser()
    private val slot = ProbeHandoffSlot(freshSource = { false }, closeInBackground = closer::closeInBackground)

    @Test
    fun `探好的句柄由取用接手`() = runBlocking {
        val handle = RecordingHandle()
        var opens = 0
        val handoff = slot.register {
            opens++
            handle
        }

        handoff.probe()

        assertEquals(1, opens)
        assertSame(handle, slot.take(expired = false))
        assertTrue("取用不派发关闭", closer.dispatched.isEmpty())
    }

    @Test
    fun `已有可用源时试连不再打开`() = runBlocking {
        val freshSlot = ProbeHandoffSlot(freshSource = { true }, closeInBackground = closer::closeInBackground)
        var opens = 0
        val handoff = freshSlot.register {
            opens++
            RecordingHandle()
        }

        handoff.probe()

        assertEquals(0, opens)
        assertNull(freshSlot.take(expired = false))
    }

    @Test
    fun `作废摘走自己登记的句柄并派给关源线程`() = runBlocking {
        val handle = RecordingHandle()
        val handoff = slot.register { handle }
        handoff.probe()

        handoff.discard()

        assertEquals(listOf<ByteSource>(handle), closer.dispatched)
        assertNull(slot.take(expired = false))
    }

    @Test
    fun `作废不误伤后一次登记的句柄`() = runBlocking {
        val first = RecordingHandle()
        val second = RecordingHandle()
        val firstHandoff = slot.register { first }
        firstHandoff.probe()
        val secondHandoff = slot.register { second }
        secondHandoff.probe()

        firstHandoff.discard()

        assertEquals("只派发被顶替的那一条", listOf<ByteSource>(first), closer.dispatched)
        assertSame(second, slot.take(expired = false))
    }

    @Test
    fun `被顶替的预置句柄派给关源线程关闭`() = runBlocking {
        val first = RecordingHandle()
        val second = RecordingHandle()
        slot.register { first }.probe()
        slot.register { second }.probe()

        assertEquals(listOf<ByteSource>(first), closer.dispatched)
        assertSame(second, slot.take(expired = false))
    }

    @Test
    fun `已取用的句柄再作废不重复派发关闭`() = runBlocking {
        val handle = RecordingHandle()
        val handoff = slot.register { handle }
        handoff.probe()
        assertSame(handle, slot.take(expired = false))

        handoff.discard()

        assertTrue(closer.dispatched.isEmpty())
    }

    @Test
    fun `作废之后迟到的句柄直接派给关源线程关闭`() = runBlocking {
        val handle = RecordingHandle()
        val opening = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val handoff = slot.register {
            opening.complete(Unit)
            release.await()
            handle
        }

        val probing = launch { handoff.probe() }
        opening.await()
        handoff.discard()
        release.complete(Unit)
        probing.join()

        assertEquals(listOf<ByteSource>(handle), closer.dispatched)
        assertNull(slot.take(expired = false))
    }

    @Test
    fun `陈旧时取用把预置句柄派给关源线程关闭`() = runBlocking {
        val handle = RecordingHandle()
        slot.register { handle }.probe()

        assertNull(slot.take(expired = true))
        assertEquals(listOf<ByteSource>(handle), closer.dispatched)
    }

    @Test
    fun `关闭后不再收下新的登记`() = runBlocking {
        slot.close()
        val handle = RecordingHandle()
        val handoff = slot.register { handle }

        handoff.probe()

        assertEquals(listOf<ByteSource>(handle), closer.dispatched)
        assertNull(slot.take(expired = false))
    }

    @Test
    fun `关闭时把槽里的预置句柄交回调用方关闭`() = runBlocking {
        val handle = RecordingHandle()
        slot.register { handle }.probe()

        assertSame(handle, slot.close())

        assertTrue("关闭交回调用方处理", closer.dispatched.isEmpty())
        assertNull(slot.take(expired = false))
    }

    @Test
    fun `没有预置槽的登记把打开的句柄直接交给关源线程关闭`() = runBlocking {
        val handle = RecordingHandle()
        var opens = 0
        val handoff = ProbeHandoffSlot.withoutSlot(
            open = {
                opens++
                handle
            },
            closeInBackground = closer::closeInBackground,
        )

        handoff.probe()

        assertEquals(1, opens)
        assertEquals(listOf<ByteSource>(handle), closer.dispatched)
    }
}
