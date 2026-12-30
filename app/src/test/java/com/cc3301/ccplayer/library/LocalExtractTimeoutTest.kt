package com.cc3301.ccplayer.library

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LocalExtractTimeoutTest {
    @Test
    fun `候选循环整体超上限即结束`() = runTest {
        var decoded = 0
        val thrown = runCatching {
            withLocalExtractTimeout {
                decoded += 1
                delay(Long.MAX_VALUE)
                decoded += 1
                "帧"
            }
        }.exceptionOrNull()
        assertEquals(1, decoded)
        val stageFailure = thrown as? PreviewStageException
        assertEquals(PreviewFailureStage.Timeout, stageFailure?.stage)
    }

    @Test
    fun `未超时按原样返回`() = runTest {
        assertNull(withLocalExtractTimeout<String> { null })
        assertEquals("帧", withLocalExtractTimeout { "帧" })
    }

    @Test
    fun `非超时的失败原样抛出`() = runTest {
        val failure = PreviewStageException(PreviewFailureStage.Decode, "视频抽帧失败")
        val thrown = runCatching {
            withLocalExtractTimeout<String> { throw failure }
        }.exceptionOrNull()
        assertSame(failure, thrown)
    }
}
