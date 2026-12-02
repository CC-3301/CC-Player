package com.cc3301.ccplayer.network

import com.cc3301.ccplayer.library.FakeMediaFileTree
import com.cc3301.ccplayer.library.MediaFailure
import com.cc3301.ccplayer.library.MediaSourceException
import com.cc3301.ccplayer.library.NetworkMediaReads
import com.cc3301.ccplayer.library.testDirectory
import com.cc3301.ccplayer.library.testVideo
import com.cc3301.ccplayer.streaming.ByteSource
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 记录打开位置的假读取接缝。 */
private class RecordingReads : NetworkMediaReads {

    val opened = mutableListOf<String>()

    override suspend fun openRead(location: String, size: Long): ByteSource {
        opened += location
        return object : ByteSource {
            override val size: Long = 0
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = 0
            override fun close() = Unit
        }
    }
}

/** 记录试连的假播放打开器：本用例只看分派，不建字节源。 */
private class RecordingPlaybackSource : NetworkSource {

    val probed = mutableListOf<String>()

    override fun prepare(location: String): PreparedSource = object : PreparedSource {
        override suspend fun probe(location: String) {
            probed += location
        }

        override fun discard() = Unit
    }

    override fun open(location: String): ByteSource = throw UnsupportedOperationException("本用例不建字节源")
}

class MediaSourcesTest {

    private val local = FakeMediaFileTree()
    private val smbTree = FakeMediaFileTree()
    private val webDavTree = FakeMediaFileTree()
    private val smbReads = RecordingReads()
    private val webDavReads = RecordingReads()
    private val smbSource = RecordingPlaybackSource()
    private val webDavSource = RecordingPlaybackSource()
    private val smbVerified = mutableListOf<String>()
    private val webDavVerified = mutableListOf<String>()

    private val webDav = ProtocolSources(
        tree = webDavTree,
        reads = webDavReads,
        verifier = NetworkSourceVerifier { url, _, _ -> webDavVerified += url },
        openPlayback = { webDavSource },
    )

    private val sources = MediaSources(
        localTree = local,
        byScheme = mapOf(
            "smb" to ProtocolSources(
                tree = smbTree,
                reads = smbReads,
                verifier = NetworkSourceVerifier { url, _, _ -> smbVerified += url },
                openPlayback = { smbSource },
            ),
            "http" to webDav,
            "https" to webDav,
        ),
    )

    private val smbMovie = "smb://nas/media/电影.mkv"
    private val davMovie = "https://dav.example.com/dav/电影.mkv"

    private var streams: NetworkStreams? = null

    @After
    fun tearDown() {
        streams?.close()
    }

    @Test
    fun `本地位置的目录走本地文件树`() = runTest {
        val directory = testDirectory("媒体", "content://root/媒体")
        local.addDirectory(directory, testVideo("电影.mkv", "content://root/媒体/电影.mkv"))

        assertEquals(listOf("电影.mkv"), sources.children(directory).map { it.name })
    }

    @Test
    fun `网络位置的目录走对应协议的文件树`() = runTest {
        val directory = testDirectory("media", "smb://nas/media")
        smbTree.addDirectory(directory, testVideo("电影.mkv", "smb://nas/media/电影.mkv"))
        local.addDirectory(directory, testVideo("不该出现.mkv", "smb://nas/media/不该出现.mkv"))

        assertEquals(listOf("电影.mkv"), sources.children(directory).map { it.name })
    }

    @Test
    fun `方案大小写不影响分派`() = runTest {
        val directory = testDirectory("media", "SMB://nas/media")
        smbTree.addDirectory(directory, testVideo("电影.mkv", "SMB://nas/media/电影.mkv"))

        assertEquals(listOf("电影.mkv"), sources.children(directory).map { it.name })
    }

    @Test
    fun `解析按方案分派`() = runTest {
        val localRoot = testDirectory("媒体", "content://root/媒体")
        val networkRoot = testDirectory("media", "smb://nas/media")
        local.addDirectory(localRoot)
        smbTree.addDirectory(networkRoot)

        assertEquals(localRoot, sources.resolve(localRoot.location))
        assertEquals(networkRoot, sources.resolve(networkRoot.location))
    }

    @Test
    fun `未知方案解析为空`() = runTest {
        assertNull(sources.resolve("ftp://nas/media"))
        assertNull(sources.resolve("root/媒体"))
    }

    @Test
    fun `未知方案读目录给出找不到原因`() = runTest {
        val exception = runCatching { sources.children(testDirectory("media", "ftp://nas/media")) }.exceptionOrNull()

        assertEquals(MediaFailure.NotFound, (exception as MediaSourceException).failure)
    }

    @Test
    fun `预览读按方案分派`() = runTest {
        sources.openRead(smbMovie, 4096).close()
        sources.openRead("http://dav.example.com/dav/歌.mp3", 1024).close()

        assertEquals(listOf(smbMovie), smbReads.opened)
        assertEquals(listOf("http://dav.example.com/dav/歌.mp3"), webDavReads.opened)
    }

    @Test
    fun `未知方案预览读给出来源失败`() = runTest {
        val exception = runCatching { sources.openRead("ftp://nas/media/电影.mkv", 0) }.exceptionOrNull()

        assertEquals(MediaFailure.NotFound, (exception as MediaSourceException).failure)
    }

    @Test
    fun `地址校验按方案分派`() = runTest {
        sources.verify(url = "smb://nas/media", username = "cc", password = "secret")
        sources.verify(url = "HTTPS://dav.example.com/dav", username = "cc", password = "secret")

        assertEquals(listOf("smb://nas/media"), smbVerified)
        assertEquals(listOf("HTTPS://dav.example.com/dav"), webDavVerified)
    }

    @Test
    fun `未知方案校验给出找不到原因`() = runTest {
        val exception = runCatching { sources.verify(url = "ftp://nas/media", username = "cc", password = "secret") }
            .exceptionOrNull()

        assertEquals(MediaFailure.NotFound, (exception as MediaSourceException).failure)
    }

    @Test
    fun `播放打开器按方案分派`() = runTest {
        val proxy = sources.playbackStreams()
        streams = proxy

        proxy.prepare(smbMovie).probe(smbMovie)
        proxy.prepare(davMovie).probe(davMovie)

        assertEquals(listOf(smbMovie), smbSource.probed)
        assertEquals(listOf(davMovie), webDavSource.probed)
    }

    @Test
    fun `同一协议登记在多个方案下共用一条回环服务端`() {
        val proxy = sources.playbackStreams()
        streams = proxy

        val http = proxy.urlFor("http://dav.example.com/dav/电影.mkv")
        val https = proxy.urlFor("https://dav.example.com/dav/歌.mp3")
        val smb = proxy.urlFor(smbMovie)

        assertEquals(portOf(http), portOf(https))
        assertNotEquals(portOf(smb), portOf(http))
    }

    private fun portOf(url: String): String =
        url.substringAfter("127.0.0.1:").substringBefore("/")
}
