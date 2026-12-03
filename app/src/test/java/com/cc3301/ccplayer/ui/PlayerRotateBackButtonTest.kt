package com.cc3301.ccplayer.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerRotateBackButtonTest {

    /** 横屏铺满时安全区即整屏；2 倍密度下按钮半径与 24dp 判据都是 48px。 */
    private fun anchorFacts(
        pointer: Offset? = Offset(400f, 900f),
        pointerVisible: Boolean = true,
        barsPresent: Boolean = true,
        before: ScreenOrientation = ScreenOrientation.Portrait,
        now: ScreenOrientation = ScreenOrientation.Landscape,
        rotateButton: Rect = LANDSCAPE_ROTATE_BUTTON,
        safeArea: Rect = FULL_SCREEN,
    ) = RotateBackFacts(
        pointer = pointer,
        pointerVisible = pointerVisible,
        barsPresent = barsPresent,
        before = before,
        now = now,
        rotateButton = rotateButton,
        safeArea = safeArea,
        radiusPx = RADIUS_PX,
        onButtonGapPx = RADIUS_PX,
    )

    private fun scene(
        orientation: ScreenOrientation,
        barsPresent: Boolean = true,
        safeArea: Rect = FULL_SCREEN,
    ) = RotateBackScene(
        orientation = orientation,
        barsPresent = barsPresent,
        safeArea = safeArea,
    )

    @Test
    fun `竖屏点转屏按钮后指针原地浮出转回按钮`() {
        val anchor = rotateBackAnchor(anchorFacts())

        assertEquals(400f, anchor!!.x, TOLERANCE)
        assertEquals(900f, anchor.y, TOLERANCE)
    }

    @Test
    fun `触屏取不到指针位置时不出`() {
        assertNull(rotateBackAnchor(anchorFacts(pointer = null)))
    }

    @Test
    fun `指针不可见时不出`() {
        assertNull(rotateBackAnchor(anchorFacts(pointerVisible = false)))
    }

    @Test
    fun `控制层隐藏时不出`() {
        assertNull(rotateBackAnchor(anchorFacts(barsPresent = false)))
    }

    @Test
    fun `方向没变时不出`() {
        assertNull(rotateBackAnchor(anchorFacts(now = ScreenOrientation.Portrait)))
        assertNull(
            rotateBackAnchor(
                anchorFacts(before = ScreenOrientation.Portrait, now = ScreenOrientation.ReversePortrait),
            ),
        )
    }

    @Test
    fun `指针压在新方向的转屏按钮上时不出`() {
        val button = LANDSCAPE_ROTATE_BUTTON

        assertNull(rotateBackAnchor(anchorFacts(pointer = Offset(2224f, 24f), rotateButton = button)))
        // 距按钮 48px（2 倍密度下的 24dp）算压上，再多 1px 才浮出。
        assertNull(rotateBackAnchor(anchorFacts(pointer = Offset(2296f, 24f), rotateButton = button)))
        val anchor = rotateBackAnchor(anchorFacts(pointer = Offset(2297f, 24f), rotateButton = button))
        assertEquals(2297f, anchor!!.x, TOLERANCE)
    }

    @Test
    fun `指针超出屏幕时向屏幕内裁`() {
        val anchor = rotateBackAnchor(anchorFacts(pointer = Offset(3000f, 2000f)))

        assertEquals(2352f, anchor!!.x, TOLERANCE)
        assertEquals(1032f, anchor.y, TOLERANCE)
    }

    @Test
    fun `指针落进系统安全区时向屏幕内裁`() {
        val safeArea = Rect(0f, 60f, 2400f, 1000f)

        val anchor = rotateBackAnchor(anchorFacts(pointer = Offset(10f, 20f), safeArea = safeArea))

        assertEquals(48f, anchor!!.x, TOLERANCE)
        assertEquals(108f, anchor.y, TOLERANCE)
    }

    @Test
    fun `按钮左上角是指针位置减去半径`() {
        val clock = FakeClock()
        val button = clickedButton(clock, pointer = Offset(400f, 900f))

        clock.now = 16L
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertEquals(352, button.topLeft!!.x)
        assertEquals(852, button.topLeft!!.y)
    }

    @Test
    fun `点击后方向没变，之后无关的方向变化不得结算出按钮`() {
        val clock = FakeClock()
        val button = clickedButton(clock, pointer = Offset(400f, 900f))

        // 点完转屏按钮后设备锁在竖屏，方向一直没变；之后系统自动转横屏。
        clock.now = 5_000L
        button.onOrientationChanged(scene(ScreenOrientation.Landscape))
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertNull(button.topLeft)
    }

    @Test
    fun `一次点击只结算一次方向变化`() {
        val clock = FakeClock()
        val button = clickedButton(clock, pointer = Offset(400f, 900f))
        clock.now = 16L
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))
        assertNotNull(button.topLeft)

        // 之后的转屏不是这次点击的结果，按钮原地留着，直到点击或控制层隐藏。
        clock.now = 40L
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))
        assertEquals(352, button.topLeft!!.x)
    }

    @Test
    fun `超过时限的方向变化不结算`() {
        val settled = FakeClock()
        val buttonWithinTime = clickedButton(settled, pointer = Offset(400f, 900f))
        settled.now = PLAYER_ROTATE_BACK_REQUEST_MILLIS - 1
        buttonWithinTime.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))
        assertNotNull(buttonWithinTime.topLeft)

        val expired = FakeClock()
        val buttonAtDeadline = clickedButton(expired, pointer = Offset(400f, 900f))
        expired.now = PLAYER_ROTATE_BACK_REQUEST_MILLIS
        buttonAtDeadline.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))
        assertNull(buttonAtDeadline.topLeft)
    }

    @Test
    fun `计时到点丢弃请求，之后的方向变化不出按钮`() {
        val clock = FakeClock()
        val button = clickedButton(clock, pointer = Offset(400f, 900f))

        clock.now = PLAYER_ROTATE_BACK_REQUEST_MILLIS
        button.discardRequest(serial = button.clickSerial)
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertNull(button.topLeft)
    }

    @Test
    fun `旧的计时不丢弃新一次点击的请求`() {
        val clock = FakeClock()
        val button = clickedButton(clock, pointer = Offset(400f, 900f))
        val staleSerial = button.clickSerial

        clock.now = 100L
        button.onRotateButtonClicked(pointerVisible = true, orientation = ScreenOrientation.Portrait)
        button.discardRequest(serial = staleSerial)
        clock.now = 120L
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertNotNull(button.topLeft)
    }

    @Test
    fun `控制层隐藏后这次请求作废`() {
        val clock = FakeClock()
        val button = clickedButton(clock, pointer = Offset(400f, 900f))

        clock.now = 16L
        button.onBarsPresenceChanged(present = false)
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertNull(button.topLeft)
    }

    @Test
    fun `点了转回按钮后方向再变也不出`() {
        val clock = FakeClock()
        val button = clickedButton(clock, pointer = Offset(400f, 900f))
        clock.now = 16L
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))
        assertNotNull(button.topLeft)

        button.dismiss()
        assertNull(button.topLeft)
        clock.now = 32L
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertNull(button.topLeft)
    }

    @Test
    fun `新方向的转屏按钮矩形还没上报时不结算`() {
        val clock = FakeClock()
        val button = rotateBackButton(clock)
        button.onPointerEvent(PointerType.Mouse, Offset(400f, 900f))
        button.onRotateButtonBounds(PORTRAIT_ROTATE_BUTTON, scene(ScreenOrientation.Portrait))
        button.onRotateButtonClicked(pointerVisible = true, orientation = ScreenOrientation.Portrait)

        clock.now = 16L
        button.onOrientationChanged(scene(ScreenOrientation.Landscape))

        assertNull(button.topLeft)
    }

    @Test
    fun `新方向的矩形上报后才结算`() {
        val clock = FakeClock()
        val button = rotateBackButton(clock)
        button.onPointerEvent(PointerType.Mouse, Offset(400f, 900f))
        button.onRotateButtonBounds(PORTRAIT_ROTATE_BUTTON, scene(ScreenOrientation.Portrait))
        button.onRotateButtonClicked(pointerVisible = true, orientation = ScreenOrientation.Portrait)
        clock.now = 16L
        button.onOrientationChanged(scene(ScreenOrientation.Landscape))

        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertEquals(352, button.topLeft!!.x)
        assertEquals(852, button.topLeft!!.y)
    }

    @Test
    fun `指针压在新方向按钮上时不能用旧矩形判成不重合`() {
        val clock = FakeClock()
        val button = rotateBackButton(clock)
        // 指针在新方向按钮上，离竖屏按钮很远：拿旧矩形判会错误地浮出按钮。
        button.onPointerEvent(PointerType.Mouse, Offset(2224f, 24f))
        button.onRotateButtonBounds(PORTRAIT_ROTATE_BUTTON, scene(ScreenOrientation.Portrait))
        button.onRotateButtonClicked(pointerVisible = true, orientation = ScreenOrientation.Portrait)

        clock.now = 16L
        button.onOrientationChanged(scene(ScreenOrientation.Landscape))
        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))

        assertNull(button.topLeft)
    }

    @Test
    fun `指针停在旧方向的按钮位置时不得提前判成压在新方向按钮上`() {
        val clock = FakeClock()
        val button = rotateBackButton(clock)
        // 指针停在竖屏按钮上：拿旧矩形判会误判成压在新方向按钮上而不出。
        button.onPointerEvent(PointerType.Mouse, Offset(1056f, 24f))
        button.onRotateButtonBounds(PORTRAIT_ROTATE_BUTTON, scene(ScreenOrientation.Portrait))
        button.onRotateButtonClicked(pointerVisible = true, orientation = ScreenOrientation.Portrait)

        clock.now = 16L
        button.onOrientationChanged(scene(ScreenOrientation.Landscape))
        assertNull(button.topLeft)

        button.onRotateButtonBounds(LANDSCAPE_ROTATE_BUTTON, scene(ScreenOrientation.Landscape))
        assertEquals(1008, button.topLeft!!.x)
        assertEquals(0, button.topLeft!!.y)
    }

    private fun rotateBackButton(clock: FakeClock) =
        PlayerRotateBackButton(density = Density(DENSITY_SCALE), elapsedMillis = clock.elapsedMillis)

    /** 点一次顶栏转屏按钮（竖屏），指针已经记好。 */
    private fun clickedButton(clock: FakeClock, pointer: Offset): PlayerRotateBackButton =
        rotateBackButton(clock).apply {
            onPointerEvent(PointerType.Mouse, pointer)
            onRotateButtonClicked(pointerVisible = true, orientation = ScreenOrientation.Portrait)
        }

    private class FakeClock(var now: Long = 0L) {
        val elapsedMillis: () -> Long = { now }
    }

    private companion object {
        const val TOLERANCE = 0.001f
        const val DENSITY_SCALE = 2f
        const val RADIUS_PX = 48f
        val FULL_SCREEN = Rect(0f, 0f, 2400f, 1080f)
        val PORTRAIT_ROTATE_BUTTON = Rect(1032f, 0f, 1080f, 48f)
        val LANDSCAPE_ROTATE_BUTTON = Rect(2200f, 0f, 2248f, 48f)
    }
}
