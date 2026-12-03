package com.cc3301.ccplayer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

/** 转回按钮的热区：与顶栏转屏按钮同款的 48dp 圆形（ADR-0057）。 */
val PlayerRotateBackButtonSize = PlayerSideTouchTarget

/** 指针离新方向的转屏按钮 24dp 以内就算压在上面，不再出转回按钮。 */
val PlayerRotateBackOnButtonDistance = 24.dp

/** 转回按钮的淡底：浮在画面上，没有底色看不清图标。 */
val PlayerRotateBackBackgroundColor = Color.Black.copy(alpha = 0.4f)

/** 转回按钮的判定输入，坐标都是播放页内像素。 */
data class RotateBackFacts(
    /** 指针当时的位置；触屏取不到位置时为空。 */
    val pointer: Offset?,
    /** 指针当时可见。 */
    val pointerVisible: Boolean,
    /** 控制层在场。 */
    val barsPresent: Boolean,
    /** 点转屏按钮前的屏幕方向。 */
    val before: ScreenOrientation,
    /** 当前的屏幕方向。 */
    val now: ScreenOrientation,
    /** 当前方向下顶栏转屏按钮的矩形。 */
    val rotateButton: Rect,
    /** 锚点可落进的范围：播放页内扣除系统安全区。 */
    val safeArea: Rect,
    /** 转回按钮的半径。 */
    val radiusPx: Float,
    /** 指针离转屏按钮这个距离以内算压在上面。 */
    val onButtonGapPx: Float,
)

/**
 * 转回按钮的出不出与锚点：由这一个纯函数产出，返回空即不出（ADR-0057）。
 *
 * 出：指针位置可得且指针可见、控制层在场、方向族真正改变、指针没压在新方向的转屏按钮上。
 * 锚点取指针当时的屏幕位置，也就是按钮中心；越出屏幕或落进系统安全区时向屏幕内裁。
 */
fun rotateBackAnchor(facts: RotateBackFacts): Offset? {
    val pointer = facts.pointer ?: return null
    if (!facts.pointerVisible || !facts.barsPresent) return null
    if (facts.before.isLandscape() == facts.now.isLandscape()) return null
    if (distanceToRect(facts.rotateButton, pointer) <= facts.onButtonGapPx) return null
    return Offset(
        x = pointer.x.coerceIn(
            facts.safeArea.left + facts.radiusPx,
            facts.safeArea.right - facts.radiusPx,
        ),
        y = pointer.y.coerceIn(
            facts.safeArea.top + facts.radiusPx,
            facts.safeArea.bottom - facts.radiusPx,
        ),
    )
}

/** 点到矩形的距离；点在矩形内为 0。 */
private fun distanceToRect(rect: Rect, point: Offset): Float {
    val dx = maxOf(rect.left - point.x, 0f, point.x - rect.right)
    val dy = maxOf(rect.top - point.y, 0f, point.y - rect.bottom)
    return hypot(dx, dy)
}

/**
 * 转回按钮的显隐：点顶栏转屏按钮时记下指针位置，屏幕方向真正改变后按 [rotateBackAnchor] 判出锚点。
 *
 * 指针位置每次鼠标移动都会变，不参与重组，单独保存；锚点是状态，界面据此浮出按钮。
 */
class PlayerRotateBackButton {
    /** 锚点（播放页内坐标）；空表示不出。 */
    var anchor by mutableStateOf<Offset?>(null)
        private set

    /** 最近一次鼠标位置；触屏事件清空它，触屏点转屏按钮因此不出转回按钮。 */
    private var pointer: Offset? = null

    /** 当前方向下顶栏转屏按钮的矩形；由顶栏布局上报。 */
    private var rotateButton: Rect = Rect.Zero

    private var request: RotateBackRequest? = null

    /** 记一次指针事件：鼠标记下位置，触屏清空。 */
    fun onPointerEvent(pointerType: PointerType, position: Offset) {
        pointer = if (pointerType == PointerType.Mouse) position else null
    }

    /** 顶栏转屏按钮的矩形变化。 */
    fun onRotateButtonBounds(bounds: Rect) {
        rotateButton = bounds
    }

    /** 顶栏转屏按钮被点击：记下这一次转屏由它发起，以及指针当时的位置与可见性。 */
    fun onRotateButtonClicked(pointerVisible: Boolean, orientation: ScreenOrientation) {
        request = RotateBackRequest(pointer, pointerVisible, orientation)
    }

    /** 方向变化后结算一次：这次转屏按钮点击的机会只算一次，出不出看 [rotateBackAnchor]。 */
    fun settle(
        now: ScreenOrientation,
        barsPresent: Boolean,
        safeArea: Rect,
        radiusPx: Float,
        onButtonGapPx: Float,
    ) {
        val pending = request ?: return
        request = null
        anchor = rotateBackAnchor(
            RotateBackFacts(
                pointer = pending.pointer,
                pointerVisible = pending.pointerVisible,
                barsPresent = barsPresent,
                before = pending.orientation,
                now = now,
                rotateButton = rotateButton,
                safeArea = safeArea,
                radiusPx = radiusPx,
                onButtonGapPx = onButtonGapPx,
            ),
        )
    }

    /** 立即消失：转回按钮被点击后与控制层隐藏时用，不重新出现。 */
    fun dismiss() {
        anchor = null
    }
}

/** 一次转屏按钮点击记下的事实。 */
private class RotateBackRequest(
    val pointer: Offset?,
    val pointerVisible: Boolean,
    val orientation: ScreenOrientation,
)
