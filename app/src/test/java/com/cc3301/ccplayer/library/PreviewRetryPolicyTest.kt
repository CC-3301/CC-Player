package com.cc3301.ccplayer.library

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewRetryPolicyTest {
    @Test
    fun `非超时失败按 0 秒、2 秒、5 秒递进`() {
        assertEquals(0L, PreviewRetryPolicy.backoffMillis(1, PreviewFailureStage.Decode))
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(2, PreviewFailureStage.Decode))
        assertEquals(5_000L, PreviewRetryPolicy.backoffMillis(3, PreviewFailureStage.Decode))
    }

    @Test
    fun `超时失败跳过 0 秒档`() {
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(1, PreviewFailureStage.Timeout))
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(2, PreviewFailureStage.Timeout))
        assertEquals(5_000L, PreviewRetryPolicy.backoffMillis(3, PreviewFailureStage.Timeout))
    }

    @Test
    fun `没有失败阶段的记录跳过 0 秒档`() {
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(1, null))
        assertEquals(2_000L, PreviewRetryPolicy.backoffMillis(2, null))
        assertEquals(5_000L, PreviewRetryPolicy.backoffMillis(3, null))
    }

    @Test
    fun `最多重试 3 次`() {
        assertEquals(3, PreviewRetryPolicy.maxRetries)
    }
}
