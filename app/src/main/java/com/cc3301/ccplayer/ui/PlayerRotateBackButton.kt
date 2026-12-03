package com.cc3301.ccplayer.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 转回按钮的热区：与顶栏转屏按钮同款的 48dp（ADR-0057）。 */
val PlayerRotateBackButtonSize = PlayerSideTouchTarget

/** 指针离新方向的转屏按钮 24dp 以内就算压在上面，不再出转回按钮。 */
val PlayerRotateBackOnButtonDistance = 24.dp

/** 点击转屏按钮后等方向变化的时限，毫秒；时限内方向没变即丢弃这次请求（ADR-0057）。 */
const val PLAYER_ROTATE_BACK_REQUEST_MILLIS = 1500L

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

/** 锚点是按钮中心，摆放要左上角：这条换算只在这里。 */
fun rotateBackTopLeft(anchor: Offset, radiusPx: Float): IntOffset = IntOffset(
    x = (anchor.x - radiusPx).roundToInt(),
    y = (anchor.y - radiusPx).roundToInt(),
)

/** 点到矩形的距离；点在矩形内为 0。 */
private fun distanceToRect(rect: Rect, point: Offset): Float {
    val dx = maxOf(rect.left - point.x, 0f, point.x - rect.right)
    val dy = maxOf(rect.top - point.y, 0f, point.y - rect.bottom)
    return hypot(dx, dy)
}

/** 结算时读到的一次现场事实：方向、控制层在场、锚点可落进的范围。 */
data class RotateBackScene(
    /** 当前的屏幕方向。 */
    val orientation: ScreenOrientation,
    /** 控制层在场：与指针显隐、涟漪清理同一份事实。 */
    val barsPresent: Boolean,
    /** 锚点可落进的范围：播放页内扣除系统安全区。 */
    val safeArea: Rect,
)

/**
 * 转回按钮的显隐：点顶栏转屏按钮时记下一次请求，屏幕方向真正改变后按 [rotateBackAnchor] 判出锚点。
 *
 * 一次请求只有一条生命周期：点击记下 → 方向变化结算并取走 → 点击后
 * [PLAYER_ROTATE_BACK_REQUEST_MILLIS] 内没有方向变化即丢弃 → 控制层隐藏或点了转回按钮时清掉。
 * 不属于这次请求的方向变化不结算。
 *
 * 指针位置每次鼠标移动都会变，不参与重组，单独保存；[topLeft] 是状态，界面据此浮出按钮。
 */
class PlayerRotateBackButton(
    density: Density,
    private val elapsedMillis: () -> Long = { SystemClock.elapsedRealtime() },
) {
    /** 按钮左上角（播放页内像素）；空表示不出。 */
    var topLeft by mutableStateOf<IntOffset?>(null)
        private set

    /** 点击序号：界面据此在时限后丢弃这次请求。 */
    var clickSerial by mutableIntStateOf(0)
        private set

    private val radiusPx = with(density) { PlayerRotateBackButtonSize.toPx() / 2f }
    private val onButtonGapPx = with(density) { PlayerRotateBackOnButtonDistance.toPx() }

    /** 最近一次鼠标位置；触屏事件清空它，触屏点转屏按钮因此不出转回按钮。 */
    private var pointer: Offset? = null

    /** 顶栏转屏按钮最近一次上报的矩形，连同上报时的方向。 */
    private var rotateButton: MeasuredRotateButton? = null

    /** 还没结算的点击；只有它存在才可能算出按钮。 */
    private var click: RotateBackClick? = null

    /** 记一次指针事件：鼠标记下位置，触屏清空。 */
    fun onPointerEvent(pointerType: PointerType, position: Offset) {
        pointer = if (pointerType == PointerType.Mouse) position else null
    }

    /**
     * 顶栏转屏按钮的矩形上报：入参是这次布局量到的、当前方向下的矩形，
     * 与 [scene] 的方向不一致时不能拿来判。
     */
    fun onRotateButtonBounds(bounds: Rect, scene: RotateBackScene) {
        rotateButton = MeasuredRotateButton(orientation = scene.orientation, bounds = bounds)
        resolveClick(scene)
    }

    /** 方向变化后结算这次点击。 */
    fun onOrientationChanged(scene: RotateBackScene) {
        resolveClick(scene)
    }

    /** 顶栏转屏按钮被点击：记下这一次转屏由它发起，以及指针当时的位置与可见性。 */
    fun onRotateButtonClicked(pointerVisible: Boolean, orientation: ScreenOrientation) {
        clickSerial += 1
        click = RotateBackClick(
            serial = clickSerial,
            pointer = pointer,
            pointerVisible = pointerVisible,
            orientation = orientation,
            clickedAtMillis = elapsedMillis(),
        )
        // 上一次转屏留下的按钮属于上一条请求，这次点击一起收掉。
        topLeft = null
    }

    /** 点击后时限内没有方向变化：丢弃这次请求。 */
    fun discardRequest(serial: Int) {
        if (click?.serial == serial) click = null
    }

    /** 控制层在场变化：隐藏时按钮与这次请求一并清掉。 */
    fun onBarsPresenceChanged(present: Boolean) {
        if (!present) dismiss()
    }

    /** 立即消失：转回按钮被点击后与控制层隐藏时用，不重新出现。 */
    fun dismiss() {
        click = null
        topLeft = null
    }

    /**
     * 结算这一次点击：方向真正改变、且新方向的转屏按钮矩形已上报才出按钮。
     * 一次点击只结算一次；超过时限的请求不再结算。
     */
    private fun resolveClick(scene: RotateBackScene) {
        val pending = click ?: return
        if (elapsedMillis() - pending.clickedAtMillis >= PLAYER_ROTATE_BACK_REQUEST_MILLIS) {
            click = null
            return
        }
        if (pending.orientation == scene.orientation) return
        // 新方向的矩形还没量到：不拿旧矩形判，否则会把它误判成压在上面。
        val bounds = rotateButton
            ?.takeIf { it.orientation == scene.orientation }
            ?.bounds
            ?: return
        click = null
        topLeft = rotateBackAnchor(
            RotateBackFacts(
                pointer = pending.pointer,
                pointerVisible = pending.pointerVisible,
                barsPresent = scene.barsPresent,
                before = pending.orientation,
                now = scene.orientation,
                rotateButton = bounds,
                safeArea = scene.safeArea,
                radiusPx = radiusPx,
                onButtonGapPx = onButtonGapPx,
            ),
        )?.let { rotateBackTopLeft(it, radiusPx) }
    }
}

/** 一次转屏按钮点击记下的事实。 */
private class RotateBackClick(
    val serial: Int,
    val pointer: Offset?,
    val pointerVisible: Boolean,
    val orientation: ScreenOrientation,
    val clickedAtMillis: Long,
)

/** 顶栏转屏按钮的矩形，以及量到它时的方向。 */
private class MeasuredRotateButton(
    val orientation: ScreenOrientation,
    val bounds: Rect,
)
