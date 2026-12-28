package com.cc3301.ccplayer.library

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewRetryPolicyTest {
    @Test
    fun `非超时失败按 0 秒、2 秒、5 秒递进`() {
        assertEquals(0L, PreviewRetryPolicy.backoffMillis(1, timedOut = false))
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(2, timedOut = false))
        assertEquals(5_000L, PreviewRetryPolicy.backoffMillis(3, timedOut = false))
    }

    @Test
    fun `超时失败跳过 0 秒档`() {
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(1, timedOut = true))
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(2, timedOut = true))
        assertEquals(5_000L, PreviewRetryPolicy.backoffMillis(3, timedOut = true))
    }

    @Test
    fun `最多重试 3 次`() {
        assertEquals(3, PreviewRetryPolicy.maxRetries)
    }
}
