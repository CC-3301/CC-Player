package com.cc3301.ccplayer.library

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class VideoFramePipelineDispatchTest {
    @Test
    fun `Matroska 只走 Media3`() = runTest {
        var systemCalls = 0
        val result = withVideoFramePipeline(
            name = "样本.MKV",
            matroska = { "Media3" },
            system = {
                systemCalls += 1
                "系统取帧"
            },
        )
        assertEquals("Media3", result)
        assertEquals(0, systemCalls)
    }

    @Test
    fun `非 MKV 只走系统取帧`() = runTest {
        var matroskaCalls = 0
        val result = withVideoFramePipeline(
            name = "样本.mp4",
            matroska = {
                matroskaCalls += 1
                "Media3"
            },
            system = { "系统取帧" },
        )
        assertEquals("系统取帧", result)
        assertEquals(0, matroskaCalls)
    }

    @Test
    fun `系统取帧失败不回退 Media3`() = runTest {
        var matroskaCalls = 0
        val failure = PreviewStageException(PreviewFailureStage.Decode, "视频抽帧失败")
        val thrown = runCatching {
            withVideoFramePipeline(
                name = "样本.mp4",
                matroska = { matroskaCalls += 1 },
                system = { throw failure },
            )
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertEquals(0, matroskaCalls)
    }
}
