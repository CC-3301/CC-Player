package com.cc3301.ccplayer.diagnostics

import android.content.res.Configuration
import java.util.Locale

data class ConfigurationSnapshot(
    val uiMode: Int,
    val fontScale: Float,
    val densityDpi: Int,
    val locale: String,
    val screenWidthDp: Int,
    val screenHeightDp: Int,
    val smallestScreenWidthDp: Int,
    val orientation: Int,
    val screenLayout: Int,
    val keyboard: Int,
    val keyboardHidden: Int,
    val navigation: Int,
    val touchscreen: Int,
    val colorMode: Int,
)

/** 进程级最近一次配置快照：界面重建后仍然存在，进程重启后为空。 */
object LastConfigurationSnapshot {
    @Volatile
    var value: ConfigurationSnapshot? = null
}

fun configurationSnapshot(config: Configuration): ConfigurationSnapshot = ConfigurationSnapshot(
    uiMode = config.uiMode,
    fontScale = config.fontScale,
    densityDpi = config.densityDpi,
    locale = config.locales[0].toLanguageTag(),
    screenWidthDp = config.screenWidthDp,
    screenHeightDp = config.screenHeightDp,
    smallestScreenWidthDp = config.smallestScreenWidthDp,
    orientation = config.orientation,
    screenLayout = config.screenLayout,
    keyboard = config.keyboard,
    keyboardHidden = config.keyboardHidden,
    navigation = config.navigation,
    touchscreen = config.touchscreen,
    colorMode = config.colorMode,
)

fun configurationChanges(previous: ConfigurationSnapshot?, current: ConfigurationSnapshot): List<String> {
    if (previous == null) return emptyList()
    return listOfNotNull(
        diff("uiMode", uiModeText(previous.uiMode), uiModeText(current.uiMode)),
        diff("fontScale", fontScaleText(previous.fontScale), fontScaleText(current.fontScale)),
        diff("densityDpi", previous.densityDpi, current.densityDpi),
        diff("locale", previous.locale, current.locale),
        diff("screenWidthDp", previous.screenWidthDp, current.screenWidthDp),
        diff("screenHeightDp", previous.screenHeightDp, current.screenHeightDp),
        diff("smallestScreenWidthDp", previous.smallestScreenWidthDp, current.smallestScreenWidthDp),
        diff("orientation", previous.orientation, current.orientation),
        diff("screenLayout", previous.screenLayout, current.screenLayout),
        diff("keyboard", previous.keyboard, current.keyboard),
        diff("keyboardHidden", previous.keyboardHidden, current.keyboardHidden),
        diff("navigation", previous.navigation, current.navigation),
        diff("touchscreen", previous.touchscreen, current.touchscreen),
        diff("colorMode", previous.colorMode, current.colorMode),
    )
}

/** 没有变化项时只记事件本身。 */
fun configurationChangeLine(rebuilt: Boolean, changes: List<String>): String {
    val event = if (rebuilt) "界面重建" else "系统配置变化"
    if (changes.isEmpty()) return event
    return "$event: ${changes.joinToString(", ")}"
}

private fun diff(name: String, previous: Any, current: Any): String? =
    if (previous == current) null else "$name $previous->$current"

private fun uiModeText(value: Int): String = "0x" + Integer.toHexString(value)

private fun fontScaleText(value: Float): String = String.format(Locale.US, "%.2f", value)
