package com.cc3301.ccplayer.library

import com.cc3301.ccplayer.diagnostics.Diagnostics
import com.cc3301.ccplayer.diagnostics.MemoryDiagnosticsSink
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaPreviewDiagnosticsTest {

    private val directory: File = Files.createTempDirectory("preview-diagnostics").toFile()
    private val extractor = FakeMediaPreviewExtractor()

    @After
    fun deleteDirectory() {
        directory.deleteRecursively()
    }

    @Test
    fun `缩略图抽取失败在开启时写日志`() = runTest {
        val sink = MemoryDiagnosticsSink()
        val source = source(Diagnostics(sink, UnconfinedTestDispatcher(testScheduler)).apply { enabled = true })
        val file = networkWithCredentials("电影.mkv")
        extractor.imageFailure = IOException("读取失败")

        source.preview(file)

        val text = sink.lines.joinToString("\n")
        assertTrue(text.contains("网络封面: 电影.mkv 失败"))
        assertTrue(text.contains("IOException"))
        assertFalse(text.contains(file.location))
        assertFalse(text.contains("user:pass"))
    }

    @Test
    fun `缩略图抽取失败在关闭时不写日志`() = runTest {
        val sink = MemoryDiagnosticsSink()
        val source = source(Diagnostics(sink, UnconfinedTestDispatcher(testScheduler)))
        extractor.imageFailure = IOException("读取失败")

        source.preview(networkWithCredentials("电影.mkv"))

        assertTrue(sink.lines.isEmpty())
    }

    @Test
    fun `一次网络封面抽取只写一行汇总`() = runTest {
        val sink = MemoryDiagnosticsSink()
        val source = source(Diagnostics(sink, UnconfinedTestDispatcher(testScheduler)).apply { enabled = true })
        extractor.imageBytes = byteArrayOf(1, 2, 3)

        source.preview(networkWithCredentials("电影.mkv"))

        val text = sink.lines.joinToString("\n")
        assertEquals("只写一行：$text", 1, sink.lines.count { it.startsWith("网络封面: 电影.mkv") })
        assertTrue("应记成功汇总：$text", text.contains("网络封面: 电影.mkv 成功 "))
        assertTrue("应记阶段耗时：$text", text.contains("打开=") && text.contains("等许可=") && text.contains("解码=") && text.contains("等播放读="))
        assertFalse(text.contains("入队"))
        assertFalse(text.contains("user:pass"))
    }

    private fun source(diagnostics: Diagnostics): CachedMediaPreviewSource =
        CachedMediaPreviewSource(
            extractor = extractor,
            networkPreviews = extractor,
            cache = ThumbnailCache(
                directory = directory,
                maxBytes = 1 shl 20,
                ioDispatcher = Dispatchers.Unconfined,
            ),
            diagnostics = diagnostics,
        )

    private fun networkWithCredentials(name: String) = MediaFile(
        name = name,
        location = "smb://user:pass@nas/media/$name",
        source = MediaSource.Network,
    )
}
