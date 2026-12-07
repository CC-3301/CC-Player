package com.cc3301.ccplayer.diagnostics

import android.content.res.Configuration
import java.util.Locale

/** 参与比较的界面配置快照：只留比较需要的值。 */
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

/** 取当前配置的快照。 */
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

/** 与上一次快照相比真正变化的配置项；没有上一次快照时不比较。 */
fun configurationChanges(previous: ConfigurationSnapshot?, current: ConfigurationSnapshot): List<String> {
    if (previous == null) return emptyList()
    return buildList {
        if (previous.uiMode != current.uiMode) {
            add("uiMode ${uiModeText(previous.uiMode)}->${uiModeText(current.uiMode)}")
        }
        if (previous.fontScale != current.fontScale) {
            add("fontScale ${fontScaleText(previous.fontScale)}->${fontScaleText(current.fontScale)}")
        }
        if (previous.densityDpi != current.densityDpi) {
            add("densityDpi ${previous.densityDpi}->${current.densityDpi}")
        }
        if (previous.locale != current.locale) {
            add("locale ${previous.locale}->${current.locale}")
        }
        if (previous.screenWidthDp != current.screenWidthDp) {
            add("screenWidthDp ${previous.screenWidthDp}->${current.screenWidthDp}")
        }
        if (previous.screenHeightDp != current.screenHeightDp) {
            add("screenHeightDp ${previous.screenHeightDp}->${current.screenHeightDp}")
        }
        if (previous.smallestScreenWidthDp != current.smallestScreenWidthDp) {
            add("smallestScreenWidthDp ${previous.smallestScreenWidthDp}->${current.smallestScreenWidthDp}")
        }
        if (previous.orientation != current.orientation) {
            add("orientation ${previous.orientation}->${current.orientation}")
        }
        if (previous.screenLayout != current.screenLayout) {
            add("screenLayout ${previous.screenLayout}->${current.screenLayout}")
        }
        if (previous.keyboard != current.keyboard) {
            add("keyboard ${previous.keyboard}->${current.keyboard}")
        }
        if (previous.keyboardHidden != current.keyboardHidden) {
            add("keyboardHidden ${previous.keyboardHidden}->${current.keyboardHidden}")
        }
        if (previous.navigation != current.navigation) {
            add("navigation ${previous.navigation}->${current.navigation}")
        }
        if (previous.touchscreen != current.touchscreen) {
            add("touchscreen ${previous.touchscreen}->${current.touchscreen}")
        }
        if (previous.colorMode != current.colorMode) {
            add("colorMode ${previous.colorMode}->${current.colorMode}")
        }
    }
}

/** 界面重建或系统配置变化的日志行；没有变化项时只记事件本身。 */
fun configurationChangeLine(rebuilt: Boolean, changes: List<String>): String {
    val event = if (rebuilt) "界面重建" else "系统配置变化"
    if (changes.isEmpty()) return event
    return "$event: ${changes.joinToString(", ")}"
}

private fun uiModeText(value: Int): String = "0x" + Integer.toHexString(value)

private fun fontScaleText(value: Float): String = String.format(Locale.US, "%.2f", value)
