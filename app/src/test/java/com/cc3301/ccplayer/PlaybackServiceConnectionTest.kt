package com.cc3301.ccplayer

import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.settings.ResumeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 服务连接接线：连接、断开、退绑与退服务时的顺序和出口重绑。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackServiceConnectionTest {

    private val autoPlayNext = MutableStateFlow(true)
    private val resumeMode = MutableStateFlow(ResumeMode.FromStart)
    private val decodeMode = MutableStateFlow(DecodeMode.Hardware)
    private val settings = PlaybackSettingsFlows(autoPlayNext, resumeMode, decodeMode)

    private fun connection(
        host: FakeHost,
        scope: CoroutineScope,
        discard: suspend () -> Boolean = { true },
        retain: (Set<String>) -> Unit = {},
    ) = PlaybackServiceConnection(
        host = host,
        scope = scope,
        settings = settings,
        discardByteSources = discard,
        retainSources = retain,
    )

    @Test
    fun `连上服务按顺序接好出口、收集、设置、挂载与接手`() = runTest {
        val host = FakeHost()
        val playback = FakePlayback()
        val retained = mutableListOf<Set<String>>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val connection = connection(host, scope, retain = { retained += it })

        connection.onConnected(playback)

        assertEquals("attachNetworkSources", playback.calls.first())
        assertTrue(
            playback.calls.containsAll(
                listOf(
                    "autoPlayNext=true",
                    "resumeMode=FromStart",
                    "decodeMode=Hardware",
                    "setRenderSurfaceAvailable=true",
                    "setAppInForeground=true",
                ),
            ),
        )
        assertEquals(listOf("attachPlayerScreen", "onEngineAvailable", "attemptOpenHandover"), host.calls)
        assertTrue(playback.discard!!.invoke())
        playback.retain!!.invoke(setOf("a"))
        assertEquals(listOf(setOf("a")), retained)
        scope.cancel()
    }

    @Test
    fun `设置变更继续下发到当前连接`() = runTest {
        val host = FakeHost()
        val playback = FakePlayback()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val connection = connection(host, scope)
        connection.onConnected(playback)

        autoPlayNext.value = false
        resumeMode.value = ResumeMode.LastPosition
        decodeMode.value = DecodeMode.Software

        assertEquals(false, playback.lastAutoPlayNext)
        assertEquals(ResumeMode.LastPosition, playback.lastResumeMode)
        assertEquals(DecodeMode.Software, playback.lastDecodeMode)
        scope.cancel()
    }

    @Test
    fun `启动与绑定按需执行且不重复`() = runTest {
        val host = FakeHost()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val connection = connection(host, scope)

        connection.startAndBind()
        connection.startAndBind()
        assertEquals(listOf("startService", "bindService"), host.calls)

        connection.unbind()
        connection.unbind()
        assertEquals(listOf("startService", "bindService", "unbindService"), host.calls)

        connection.bind()
        connection.bind()
        assertEquals(
            listOf("startService", "bindService", "unbindService", "bindService"),
            host.calls,
        )
        scope.cancel()
    }

    @Test
    fun `stop 先摘字节源出口、停止设置下发并拆收集与挂载，再退绑停服务`() = runTest {
        val host = FakeHost()
        val playback = FakePlayback()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val connection = connection(host, scope)
        connection.startAndBind()
        connection.onConnected(playback)
        host.calls.clear()
        playback.calls.clear()

        connection.stop()

        assertEquals(listOf("attachNetworkSources"), playback.calls)
        assertFalse(playback.discard!!.invoke())
        assertEquals(
            listOf(
                "detachPlayerScreen",
                "clearPlaybackReference",
                "resetSurfaceRecovery",
                "unbindService",
                "stopService",
            ),
            host.calls,
        )

        autoPlayNext.value = false
        connection.setAppInForeground(false)
        assertEquals(listOf("attachNetworkSources"), playback.calls)
        assertEquals(true, playback.lastForeground)
        scope.cancel()
    }

    @Test
    fun `断开只拆播放页与挂载记录，退服务仍会退绑`() = runTest {
        val host = FakeHost()
        val playback = FakePlayback()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val connection = connection(host, scope)
        connection.startAndBind()
        connection.onConnected(playback)
        host.calls.clear()
        playback.calls.clear()

        connection.onDisconnected()

        assertEquals(listOf("detachPlayerScreen", "resetSurfaceRecovery"), host.calls)
        connection.setAppInForeground(false)
        assertTrue(playback.calls.isEmpty())

        connection.stop()
        assertEquals(
            listOf(
                "detachPlayerScreen",
                "resetSurfaceRecovery",
                "detachPlayerScreen",
                "clearPlaybackReference",
                "resetSurfaceRecovery",
                "unbindService",
                "stopService",
            ),
            host.calls,
        )
        assertTrue(playback.calls.isEmpty())
        scope.cancel()
    }

    @Test
    fun `未启动绑定时停止不触碰服务`() = runTest {
        val host = FakeHost()
        val playback = FakePlayback()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val connection = connection(host, scope)
        connection.onConnected(playback)
        host.calls.clear()

        connection.stop()

        assertEquals(
            listOf("detachPlayerScreen", "clearPlaybackReference", "resetSurfaceRecovery"),
            host.calls,
        )
        scope.cancel()
    }
}

private class FakeHost : PlaybackServiceHost {
    val calls = mutableListOf<String>()
    override var foreground: Boolean = true
    override var surfaceAvailable: Boolean = true

    override fun startService() {
        calls += "startService"
    }

    override fun bindService() {
        calls += "bindService"
    }

    override fun unbindService() {
        calls += "unbindService"
    }

    override fun stopService() {
        calls += "stopService"
    }

    override fun attachPlayerScreen() {
        calls += "attachPlayerScreen"
    }

    override fun detachPlayerScreen() {
        calls += "detachPlayerScreen"
    }

    override fun clearPlaybackReference() {
        calls += "clearPlaybackReference"
    }

    override fun onEngineAvailable() {
        calls += "onEngineAvailable"
    }

    override fun resetSurfaceRecovery() {
        calls += "resetSurfaceRecovery"
    }

    override fun attemptOpenHandover() {
        calls += "attemptOpenHandover"
    }
}

private class FakePlayback : ConnectedPlayback {
    val calls = mutableListOf<String>()
    var discard: (suspend () -> Boolean)? = null
    var retain: ((Set<String>) -> Unit)? = null
    var lastAutoPlayNext: Boolean? = null
    var lastResumeMode: ResumeMode? = null
    var lastDecodeMode: DecodeMode? = null
    var lastSurfaceAvailable: Boolean? = null
    var lastForeground: Boolean? = null

    override fun attachNetworkSources(
        discardByteSources: suspend () -> Boolean,
        retain: (Set<String>) -> Unit,
    ) {
        calls += "attachNetworkSources"
        discard = discardByteSources
        this.retain = retain
    }

    override fun setAutoPlayNext(enabled: Boolean) {
        calls += "autoPlayNext=$enabled"
        lastAutoPlayNext = enabled
    }

    override fun setResumeMode(mode: ResumeMode) {
        calls += "resumeMode=$mode"
        lastResumeMode = mode
    }

    override fun setDecodeMode(mode: DecodeMode) {
        calls += "decodeMode=$mode"
        lastDecodeMode = mode
    }

    override fun setRenderSurfaceAvailable(available: Boolean) {
        calls += "setRenderSurfaceAvailable=$available"
        lastSurfaceAvailable = available
    }

    override fun setAppInForeground(foreground: Boolean) {
        calls += "setAppInForeground=$foreground"
        this.lastForeground = foreground
    }
}
