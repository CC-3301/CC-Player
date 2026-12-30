package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.playback.DecodeMode
import com.cc3301.ccplayer.settings.FakePreferencesDataStore
import com.cc3301.ccplayer.settings.OrientationMode
import com.cc3301.ccplayer.settings.ResumeMode
import com.cc3301.ccplayer.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 设置页的状态：默认值读出、改动写回。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val settings = SettingsRepository(FakePreferencesDataStore())

    private lateinit var viewModel: SettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        viewModel = SettingsViewModel(settings)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `默认值为连播开、续播、位置记忆开、硬解、屏幕方向`() = runTest {
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.autoPlayNext)
        assertTrue(state.backgroundPlayback)
        assertFalse(state.inAppBackgroundPlayback)
        assertEquals(ResumeMode.LastPosition, state.resumeMode)
        assertTrue(state.autoRestorePosition)
        assertTrue(state.restoreLastDirectory)
        assertEquals(DecodeMode.Hardware, state.decodeMode)
        assertEquals(OrientationMode.System, state.orientationMode)
        assertFalse(state.diagnosticsEnabled)
    }

    @Test
    fun `各设置项改动都写回设置并反映到状态`() = runTest {
        viewModel.setDiagnosticsEnabled(true)
        viewModel.setAutoPlayNext(false)
        viewModel.setBackgroundPlayback(false)
        viewModel.setInAppBackgroundPlayback(true)
        viewModel.setResumeMode(ResumeMode.FromStart)
        viewModel.setAutoRestorePosition(false)
        viewModel.setRestoreLastDirectory(false)
        viewModel.setDecodeMode(DecodeMode.Software)
        viewModel.setOrientationMode(OrientationMode.FollowVideo)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(settings.diagnosticsEnabled.first())
        assertTrue(state.diagnosticsEnabled)
        assertFalse(settings.autoPlayNext.first())
        assertFalse(state.autoPlayNext)
        assertFalse(settings.backgroundPlayback.first())
        assertFalse(state.backgroundPlayback)
        assertTrue(settings.inAppBackgroundPlayback.first())
        assertTrue(state.inAppBackgroundPlayback)
        assertEquals(ResumeMode.FromStart, settings.resumeMode.first())
        assertEquals(ResumeMode.FromStart, state.resumeMode)
        assertFalse(settings.autoRestorePosition.first())
        assertFalse(state.autoRestorePosition)
        assertFalse(settings.restoreLastDirectory.first())
        assertFalse(state.restoreLastDirectory)
        assertEquals(DecodeMode.Software, settings.decodeMode.first())
        assertEquals(DecodeMode.Software, state.decodeMode)
        assertEquals(OrientationMode.FollowVideo, settings.orientationMode.first())
        assertEquals(OrientationMode.FollowVideo, state.orientationMode)
    }

    @Test
    fun `已保存的设置项在状态里读出`() = runTest {
        settings.setAutoPlayNext(false)
        settings.setResumeMode(ResumeMode.FromStart)
        settings.setAutoRestorePosition(false)
        settings.setDecodeMode(DecodeMode.Software)
        settings.setOrientationMode(OrientationMode.Landscape)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.autoPlayNext)
        assertEquals(ResumeMode.FromStart, state.resumeMode)
        assertFalse(state.autoRestorePosition)
        assertEquals(DecodeMode.Software, state.decodeMode)
        assertEquals(OrientationMode.Landscape, state.orientationMode)
    }
}
