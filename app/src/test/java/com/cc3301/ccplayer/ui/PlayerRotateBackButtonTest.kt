package com.cc3301.ccplayer.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerRotateBackButtonTest {

    /** 横屏铺满时安全区即整屏；2 倍密度下按钮半径与 24dp 判据都是 48px。 */
    private fun facts(
        pointer: Offset? = Offset(400f, 900f),
        pointerVisible: Boolean = true,
        barsPresent: Boolean = true,
        before: ScreenOrientation = ScreenOrientation.Portrait,
        now: ScreenOrientation = ScreenOrientation.Landscape,
        rotateButton: Rect = Rect(2200f, 0f, 2248f, 48f),
        safeArea: Rect = Rect(0f, 0f, 2400f, 1080f),
    ) = RotateBackFacts(
        pointer = pointer,
        pointerVisible = pointerVisible,
        barsPresent = barsPresent,
        before = before,
        now = now,
        rotateButton = rotateButton,
        safeArea = safeArea,
        radiusPx = 48f,
        onButtonGapPx = 48f,
    )

    @Test
    fun `竖屏点转屏按钮后指针原地浮出转回按钮`() {
        val anchor = rotateBackAnchor(facts())

        assertEquals(400f, anchor!!.x, TOLERANCE)
        assertEquals(900f, anchor.y, TOLERANCE)
    }

    @Test
    fun `触屏取不到指针位置时不出`() {
        assertNull(rotateBackAnchor(facts(pointer = null)))
    }

    @Test
    fun `指针不可见时不出`() {
        assertNull(rotateBackAnchor(facts(pointerVisible = false)))
    }

    @Test
    fun `控制层隐藏时不出`() {
        assertNull(rotateBackAnchor(facts(barsPresent = false)))
    }

    @Test
    fun `方向没变时不出`() {
        assertNull(rotateBackAnchor(facts(now = ScreenOrientation.Portrait)))
        assertNull(
            rotateBackAnchor(
                facts(before = ScreenOrientation.Portrait, now = ScreenOrientation.ReversePortrait),
            ),
        )
    }

    @Test
    fun `指针压在新方向的转屏按钮上时不出`() {
        val button = Rect(2200f, 0f, 2248f, 48f)

        assertNull(rotateBackAnchor(facts(pointer = Offset(2224f, 24f), rotateButton = button)))
        // 距按钮 48px（2 倍密度下的 24dp）算压上，再多 1px 才浮出。
        assertNull(rotateBackAnchor(facts(pointer = Offset(2296f, 24f), rotateButton = button)))
        val anchor = rotateBackAnchor(facts(pointer = Offset(2297f, 24f), rotateButton = button))
        assertEquals(2297f, anchor!!.x, TOLERANCE)
    }

    @Test
    fun `指针超出屏幕时向屏幕内裁`() {
        val anchor = rotateBackAnchor(facts(pointer = Offset(3000f, 2000f)))

        assertEquals(2352f, anchor!!.x, TOLERANCE)
        assertEquals(1032f, anchor.y, TOLERANCE)
    }

    @Test
    fun `指针落进系统安全区时向屏幕内裁`() {
        val safeArea = Rect(0f, 60f, 2400f, 1000f)

        val anchor = rotateBackAnchor(facts(pointer = Offset(10f, 20f), safeArea = safeArea))

        assertEquals(48f, anchor!!.x, TOLERANCE)
        assertEquals(108f, anchor.y, TOLERANCE)
    }

    private companion object {
        const val TOLERANCE = 0.001f
    }
}
