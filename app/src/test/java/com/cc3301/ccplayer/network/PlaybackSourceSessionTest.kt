package com.cc3301.ccplayer.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放会话的字节源出口：同一会话共用一份，不随播放页销毁释放，只由关闭动作收尾。 */
class PlaybackSourceSessionTest {

    private class FakeStreams : NetworkStreams {
        val discarded = mutableListOf<Unit>()
        val retained = mutableListOf<Set<String>>()
        var closed = false

        override fun prepare(location: String): PreparedSource = error("本测试不准备源")

        override fun urlFor(location: String): String = location

        override fun retain(locations: Set<String>) {
            retained += locations
        }

        override fun discardByteSources() {
            discarded += Unit
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `同一会话多次取用共用一份字节源出口`() {
        var opened = 0
        val session = PlaybackSourceSession { opened += 1; FakeStreams() }

        val first = session.streams()
        val second = session.streams()

        assertSame(first, second)
        assertEquals(1, opened)
    }

    @Test
    fun `还没建过字节源时丢弃与保留不建新也不报错`() {
        var opened = 0
        val session = PlaybackSourceSession { opened += 1; FakeStreams() }

        assertFalse(session.discardByteSources())
        session.retain(setOf("a"))
        assertEquals(0, opened)
    }

    @Test
    fun `丢弃与保留转发到当前会话的字节源`() {
        val opened = FakeStreams()
        val session = PlaybackSourceSession { opened }
        session.streams()

        assertTrue(session.discardByteSources())
        session.retain(setOf("a", "b"))

        assertEquals(1, opened.discarded.size)
        assertEquals(listOf(setOf("a", "b")), opened.retained)
    }

    @Test
    fun `关闭只收尾当前会话且之后取用新建一份`() {
        val first = FakeStreams()
        val second = FakeStreams()
        val queue = ArrayDeque(listOf(first, second))
        val session = PlaybackSourceSession { queue.removeFirst() }
        session.streams()

        val closed = session.close()

        assertSame(first, closed)
        assertEquals(null, session.close())
        assertSame(second, session.streams())
    }
}
