package com.cc3301.ccplayer.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

/** 网络视频抽帧兜底策略：Media3 失败后不区分容器走系统取帧；取消不兜底。 */
class NetworkVideoFrameFallbackTest {

    @Test
    fun `Media3 成功时不调用系统取帧`() = runTest {
        var fallbackCalls = 0

        val result = withSystemVideoFrameFallback(
            primary = { "主路径" },
            fallback = {
                fallbackCalls += 1
                "系统取帧"
            },
        )

        assertEquals("主路径", result)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun `任意容器失败后都走系统取帧`() = runTest {
        val names = listOf("a.mp4", "a.mkv", "a.MKV", "a.webm", "a.mov", "a.avi", "a.flv", "a.ts", "a.wmv")
        for (name in names) {
            var fallbackCalls = 0
            val result = withSystemVideoFrameFallback<String>(
                primary = { throw PreviewStageException(PreviewFailureStage.Decode, "视频抽帧失败") },
                fallback = {
                    fallbackCalls += 1
                    "系统取帧"
                },
            )

            assertEquals(name, "系统取帧", result)
            assertEquals(name, 1, fallbackCalls)
        }
    }

    @Test
    fun `取消不触发兜底`() = runTest {
        val cancellation = CancellationException("取消")
        var fallbackCalls = 0
        try {
            withSystemVideoFrameFallback<String>(
                primary = { throw cancellation },
                fallback = {
                    fallbackCalls += 1
                    "系统取帧"
                },
            )
            fail("应抛出取消")
        } catch (thrown: CancellationException) {
            assertSame(cancellation, thrown)
        }
        assertEquals(0, fallbackCalls)
    }
}
