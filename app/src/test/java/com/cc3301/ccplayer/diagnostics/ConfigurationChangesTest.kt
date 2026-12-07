package com.cc3301.ccplayer.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class ConfigurationChangesTest {

    @Test
    fun `单个字段变化只列出这一项`() {
        val cases = listOf(
            ChangeCase("uiMode", snapshot().copy(uiMode = 0x20), listOf("uiMode 0x21->0x20")),
            ChangeCase("fontScale", snapshot().copy(fontScale = 1.15f), listOf("fontScale 1.00->1.15")),
            ChangeCase("densityDpi", snapshot().copy(densityDpi = 480), listOf("densityDpi 420->480")),
            ChangeCase("locale", snapshot().copy(locale = "en-US"), listOf("locale zh-CN->en-US")),
            ChangeCase("screenWidthDp", snapshot().copy(screenWidthDp = 891), listOf("screenWidthDp 411->891")),
            ChangeCase("screenHeightDp", snapshot().copy(screenHeightDp = 389), listOf("screenHeightDp 869->389")),
            ChangeCase(
                "smallestScreenWidthDp",
                snapshot().copy(smallestScreenWidthDp = 400),
                listOf("smallestScreenWidthDp 411->400"),
            ),
            ChangeCase("orientation", snapshot().copy(orientation = 2), listOf("orientation 1->2")),
            ChangeCase("screenLayout", snapshot().copy(screenLayout = 18), listOf("screenLayout 17->18")),
            ChangeCase("keyboard", snapshot().copy(keyboard = 2), listOf("keyboard 1->2")),
            ChangeCase("keyboardHidden", snapshot().copy(keyboardHidden = 2), listOf("keyboardHidden 1->2")),
            ChangeCase("navigation", snapshot().copy(navigation = 3), listOf("navigation 0->3")),
            ChangeCase("touchscreen", snapshot().copy(touchscreen = 3), listOf("touchscreen 1->3")),
            ChangeCase("colorMode", snapshot().copy(colorMode = 2), listOf("colorMode 0->2")),
        )

        cases.forEach { case ->
            assertEquals(case.name, case.expected, configurationChanges(snapshot(), case.after))
        }
    }

    @Test
    fun `多字段变化按配置项顺序列出`() {
        val after = snapshot().copy(
            fontScale = 1.3f,
            locale = "en-US",
            screenWidthDp = 891,
            orientation = 2,
        )

        assertEquals(
            listOf(
                "fontScale 1.00->1.30",
                "locale zh-CN->en-US",
                "screenWidthDp 411->891",
                "orientation 1->2",
            ),
            configurationChanges(snapshot(), after),
        )
    }

    @Test
    fun `配置没有变化时不列出任何项`() {
        assertEquals(emptyList<String>(), configurationChanges(snapshot(), snapshot()))
    }

    @Test
    fun `没有上一次快照时不比较`() {
        assertEquals(emptyList<String>(), configurationChanges(null, snapshot()))
    }

    @Test
    fun `日志行记录事件与变化项`() {
        assertEquals(
            "界面重建: fontScale 1.00->1.15",
            configurationChangeLine(rebuilt = true, changes = listOf("fontScale 1.00->1.15")),
        )
        assertEquals(
            "系统配置变化: uiMode 0x21->0x20",
            configurationChangeLine(rebuilt = false, changes = listOf("uiMode 0x21->0x20")),
        )
    }

    @Test
    fun `没有变化项时日志行只记事件`() {
        assertEquals("界面重建", configurationChangeLine(rebuilt = true, changes = emptyList()))
        assertEquals("系统配置变化", configurationChangeLine(rebuilt = false, changes = emptyList()))
    }

    private data class ChangeCase(
        val name: String,
        val after: ConfigurationSnapshot,
        val expected: List<String>,
    )

    private fun snapshot(): ConfigurationSnapshot = ConfigurationSnapshot(
        uiMode = 0x21,
        fontScale = 1.0f,
        densityDpi = 420,
        locale = "zh-CN",
        screenWidthDp = 411,
        screenHeightDp = 869,
        smallestScreenWidthDp = 411,
        orientation = 1,
        screenLayout = 17,
        keyboard = 1,
        keyboardHidden = 1,
        navigation = 0,
        touchscreen = 1,
        colorMode = 0,
    )
}
