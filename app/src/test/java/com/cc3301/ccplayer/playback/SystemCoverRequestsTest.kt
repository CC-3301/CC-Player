package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 系统媒体封面生成：换媒体取消上一次、补发受理与完成后回调。
 */
class SystemCoverRequestsTest {
    private val first = MediaFile(name = "a.mkv", location = "root/a.mkv")
    private val second = MediaFile(name = "b.mkv", location = "root/b.mkv")

    @Test
    fun `换媒体时取消上一次生成`() = runTest {
        val generated = mutableListOf<String>()
        val requests = SystemCoverRequests(start = { task -> launch { task() } })
        requests.switchTo(first) {
            delay(1_000)
            generated += "first"
        }
        advanceTimeBy(100)
        requests.switchTo(second) {
            delay(1_000)
            generated += "second"
        }
        advanceUntilIdle()
        assertEquals(listOf("second"), generated)
    }

    @Test
    fun `重新进入同一媒体时不打断在跑的生成`() = runTest {
        var starts = 0
        val requests = SystemCoverRequests(
            start = { task ->
                starts += 1
                launch { task() }
            },
        )
        requests.switchTo(first) { delay(1_000) }
        requests.switchTo(first) { delay(1_000) }
        advanceUntilIdle()
        assertEquals(1, starts)
    }

    @Test
    fun `同一媒体最多补发三次`() = runTest {
        var now = 0L
        var starts = 0
        val requests = SystemCoverRequests(
            start = { task ->
                starts += 1
                launch { task() }
            },
            now = { now },
        )
        requests.switchTo(first) {}
        repeat(10) {
            now += 2_000L
            requests.claimRetry(first) {}
            advanceUntilIdle()
        }
        assertEquals(4, starts)
    }

    @Test
    fun `补发两次之间至少间隔两秒`() = runTest {
        var now = 0L
        var starts = 0
        val requests = SystemCoverRequests(
            start = { task ->
                starts += 1
                launch { task() }
            },
            now = { now },
        )
        requests.switchTo(first) {}
        advanceUntilIdle()
        now = 1_999L
        requests.claimRetry(first) {}
        assertEquals(1, starts)
        now = 2_000L
        requests.claimRetry(first) {}
        advanceUntilIdle()
        assertEquals(2, starts)
    }

    @Test
    fun `生成在跑时不补发`() = runTest {
        var now = 0L
        var starts = 0
        val requests = SystemCoverRequests(
            start = { task ->
                starts += 1
                launch { task() }
            },
            now = { now },
        )
        requests.switchTo(first) { delay(10_000) }
        now += 2_000L
        requests.claimRetry(first) {}
        assertEquals(1, starts)
        advanceUntilIdle()
        now += 2_000L
        requests.claimRetry(first) {}
        advanceUntilIdle()
        assertEquals(2, starts)
    }

    @Test
    fun `服务重建后同一媒体的补发次数接着计`() = runTest {
        var now = 0L
        var starts = 0
        val requests = SystemCoverRequests(
            start = { task ->
                starts += 1
                launch { task() }
            },
            now = { now },
        )
        requests.switchTo(first) {}
        repeat(3) {
            now += 2_000L
            requests.claimRetry(first) {}
            advanceUntilIdle()
        }
        requests.switchTo(first) {}
        advanceUntilIdle()
        now += 2_000L
        requests.claimRetry(first) {}
        assertEquals(5, starts)
    }

    @Test
    fun `换到另一部媒体后补发次数从零计`() = runTest {
        var now = 0L
        var starts = 0
        val requests = SystemCoverRequests(
            start = { task ->
                starts += 1
                launch { task() }
            },
            now = { now },
        )
        requests.switchTo(first) {}
        repeat(3) {
            now += 2_000L
            requests.claimRetry(first) {}
            advanceUntilIdle()
        }
        now += 2_000L
        requests.claimRetry(first) {}
        assertEquals(4, starts)
        requests.switchTo(second) {}
        advanceUntilIdle()
        now += 2_000L
        requests.claimRetry(second) {}
        advanceUntilIdle()
        assertEquals(6, starts)
    }

    @Test
    fun `生成跑完后调用完成回调`() = runTest {
        var refreshed = false
        val requests = SystemCoverRequests(start = { task -> launch { task() } })
        requests.switchTo(first) {
            delay(100)
            refreshed = true
        }
        assertFalse(refreshed)
        advanceUntilIdle()
        assertTrue(refreshed)
    }
}
