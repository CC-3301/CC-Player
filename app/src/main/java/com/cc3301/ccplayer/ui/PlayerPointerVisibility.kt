package com.cc3301.ccplayer.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 播放页鼠标指针的显隐与自动隐藏计时。
 *
 * 指针静止满 [PLAYER_POINTER_HIDE_DELAY_MILLIS] 即隐藏；隐藏后鼠标一移动指针就恢复，不设距离判据。
 * 按住拖动期间既不唤出指针，也不重置隐藏计时；控制层在场时指针直接跟随鼠标，见 [pointerFollowsBars]。
 */
class PlayerPointerVisibility(
    private val elapsedMillis: () -> Long = { SystemClock.elapsedRealtime() },
) {

    var visible by mutableStateOf(true)
        private set

    /** 最近一次显示指针的时刻；只被计时协程读取，不参与重组。 */
    var lastActivityAtMillis: Long = elapsedMillis()
        private set

    /**
     * 指针移动：隐藏时立刻恢复，可见时按这次移动重新计时。
     * 只有鼠标参与（[mouse] 为真）：触摸与笔的移动不唤出指针，也不重置计时。按住拖动不参与判定。
     */
    fun onPointerMove(pressed: Boolean, mouse: Boolean = true) {
        if (!mouse || pressed) return
        show()
    }

    /** 显示指针并重新计时。 */
    private fun show() {
        visible = true
        lastActivityAtMillis = elapsedMillis()
    }

    /** 隐藏指针。 */
    private fun hide() {
        visible = false
    }

    /** 距自动隐藏的剩余毫秒；指针已隐藏时返回 -1。 */
    fun millisUntilHide(): Long {
        if (!visible) return -1L
        return (PLAYER_POINTER_HIDE_DELAY_MILLIS - (elapsedMillis() - lastActivityAtMillis)).coerceAtLeast(0L)
    }

    /** 静止满 [PLAYER_POINTER_HIDE_DELAY_MILLIS] 后隐藏指针。 */
    fun hideIfExpired() {
        if (!visible) return
        if (elapsedMillis() - lastActivityAtMillis >= PLAYER_POINTER_HIDE_DELAY_MILLIS) {
            hide()
        }
    }

    /** 控制层在场状态变化：在场时指针一并出现，离场时一并隐藏。 */
    fun onControlLayerPresenceChanged(present: Boolean) {
        if (present) show() else hide()
    }
}

/**
 * 指针自动隐藏循环：指针隐藏期间挂起等它重新出现，出现后按剩余时间等待，到点隐藏。
 * 循环常驻不退出，指针被重新唤起后计时自然继续，不存在计时中断的空档。
 */
suspend fun runPointerAutoHide(
    pointer: PlayerPointerVisibility,
    awaitVisible: suspend () -> Unit,
    delayMillis: suspend (Long) -> Unit,
) {
    while (true) {
        awaitVisible()
        val remaining = pointer.millisUntilHide()
        if (remaining > 0L) delayMillis(remaining)
        pointer.hideIfExpired()
    }
}

/**
 * 指针跟随控制层的在场状态：在场时指针一并出现并跟随鼠标，离开时一并隐藏。只改指针，不碰控制层，
 * 控件显隐仍只由用户操作决定。
 */
fun pointerFollowsBars(barsPresent: Boolean, pointer: PlayerPointerVisibility) {
    pointer.onControlLayerPresenceChanged(barsPresent)
}
