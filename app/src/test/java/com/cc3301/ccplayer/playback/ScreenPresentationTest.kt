package com.cc3301.ccplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画面呈现 module：屏上画面、黑底闸、摆放结论与载体帧判定的直接单测。
 * 加载代际迁移由 PlaybackController 编排，这里只验证画面呈现自己的状态迁移。
 */
class ScreenPresentationTest {

    private fun screen(): ScreenPresentation = ScreenPresentation()

    @Test
    fun `首次打开从黑屏开始且黑屏显示提示`() {
        val screen = screen()

        screen.beginFirst()
        screen.settle(targetAspectRatio = null, targetHasVideo = true)

        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertNull(screen.originAspectRatio)
        assertFalse(screen.holdBlack)
        assertFalse(screen.quietBlack.value)
        assertFalse(screen.picturePlacement.value.showsPicture)
        assertTrue(screen.picturePlacement.value.blackLayer)
    }

    @Test
    fun `打开新目标铺黑且不显示缓冲提示`() {
        val screen = screen()
        screen.beginFirst()
        screen.showTargetFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertTrue(screen.picturePlacement.value.showsPicture)

        screen.beginOpen()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertFalse(screen.picturePlacement.value.showsPicture)
        assertTrue(screen.quietBlack.value)
        assertTrue(screen.picturePlacement.value.blackLayer)
    }

    @Test
    fun `切集沿用原片画面与比例且出声由引擎决定`() {
        val screen = screen()

        screen.beginSwitch(inheritOrigin = true, originAspectRatio = 16.0 / 9.0, quietBlack = false)
        screen.onPlacementFacts(1600, 900, orientationPending = false)
        screen.settle(targetAspectRatio = 4.0 / 3.0, targetHasVideo = true)

        assertEquals(ScreenFrame.Origin, screen.screenFrame)
        assertEquals(16.0 / 9.0, screen.originAspectRatio!!, 0.0001)
        assertTrue(screen.picturePlacement.value.showsPicture)
        assertEquals(16.0 / 9.0, screen.picturePlacement.value.aspectRatio!!, 0.0001)
        assertEquals(1600f, screen.picturePlacement.value.viewport.width, 0.01f)
        assertEquals(900f, screen.picturePlacement.value.viewport.height, 0.01f)
        assertFalse(screen.quietBlack.value)
    }

    @Test
    fun `后台切集不沿用画面并静默黑屏`() {
        val screen = screen()

        screen.beginSwitch(inheritOrigin = false, originAspectRatio = null, quietBlack = true)
        screen.onPlacementFacts(1920, 1080, orientationPending = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertNull(screen.originAspectRatio)
        assertTrue(screen.quietBlack.value)
        assertFalse(screen.picturePlacement.value.showsPicture)
        assertTrue(screen.picturePlacement.value.blackLayer)
        assertEquals(16.0 / 9.0, screen.picturePlacement.value.aspectRatio!!, 0.0001)
    }

    @Test
    fun `恢复原片沿用屏上画面与黑底`() {
        val screen = screen()

        screen.beginRestore(ScreenFrame.Origin, originAspectRatio = 4.0 / 3.0, holdBlack = true)
        screen.onPlacementFacts(1200, 900, orientationPending = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        assertEquals(ScreenFrame.Origin, screen.screenFrame)
        assertEquals(4.0 / 3.0, screen.originAspectRatio!!, 0.0001)
        assertTrue(screen.holdBlack)
        assertFalse(screen.quietBlack.value)
        assertFalse(screen.picturePlacement.value.showsPicture)
        assertEquals(4.0 / 3.0, screen.picturePlacement.value.aspectRatio!!, 0.0001)
        assertTrue(screen.picturePlacement.value.blackLayer)
    }

    @Test
    fun `新帧上屏才把画面交给本代际`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = true, originAspectRatio = 16.0 / 9.0, quietBlack = true)
        screen.settle(targetAspectRatio = 4.0 / 3.0, targetHasVideo = true)
        assertEquals(ScreenFrame.Origin, screen.screenFrame)
        assertTrue(screen.picturePlacement.value.showsPicture)
        assertFalse(screen.quietBlack.value)

        screen.showTargetFrame()
        screen.settle(targetAspectRatio = 4.0 / 3.0, targetHasVideo = true)

        assertEquals(ScreenFrame.Target, screen.screenFrame)
        assertFalse(screen.quietBlack.value)
        assertEquals(4.0 / 3.0, screen.picturePlacement.value.aspectRatio!!, 0.0001)
    }

    @Test
    fun `撤帧、挂黑底与静默黑屏都由画面呈现记`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = true, originAspectRatio = 16.0 / 9.0, quietBlack = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        // 撤帧不改变这次黑屏是否显示提示。
        screen.dropFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertNull(screen.originAspectRatio)
        assertFalse(screen.quietBlack.value)

        screen.dropFrameQuietly()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertTrue(screen.quietBlack.value)

        screen.setQuietBlack(false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertFalse(screen.quietBlack.value)

        // 接管信号到了却等不到帧：撤帧并按黑底等原片重新出帧。
        screen.showTargetFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        screen.abandonFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertTrue(screen.holdBlack)

        // 用户操作解除片尾黑底。
        screen.setHoldBlack(false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertFalse(screen.holdBlack)
    }

    @Test
    fun `开始新一轮加载清掉上一轮的目标画面与输出确认`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = false, originAspectRatio = null, quietBlack = true)
        screen.noteOutputLive(atMillis = 100)
        screen.showTargetFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertEquals(ScreenFrame.Target, screen.screenFrame)
        assertTrue(screen.outputLive)

        screen.resetForNewLoad()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertFalse(screen.outputLive)
        assertEquals(100L, screen.outputLiveAtMillis)

        screen.resetOutputLiveAtMillis()
        assertNull(screen.outputLiveAtMillis)
    }

    @Test
    fun `接管视频输出只记第一次时刻`() {
        val screen = screen()

        screen.noteOutputLive(atMillis = 30)
        screen.noteOutputLive(atMillis = 40)

        assertTrue(screen.outputLive)
        assertEquals(30L, screen.outputLiveAtMillis)
    }

    @Test
    fun `撤帧计数只在画面由有变无时递增`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = true, originAspectRatio = 16.0 / 9.0, quietBlack = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertEquals(0L, screen.frameDiscards.value)

        screen.dropFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertEquals(1L, screen.frameDiscards.value)

        // 屏上本来就没有画面：重复派生不再作废。
        screen.dropFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertEquals(1L, screen.frameDiscards.value)
    }

    @Test
    fun `撤销交接恢复交接前的画面与比例`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = true, originAspectRatio = 4.0 / 3.0, quietBlack = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        screen.showTargetFrame()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        val snapshot = screen.beginHandover(capture = true, currentAspectRatio = 16.0 / 9.0)
        assertNotNull(snapshot)
        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertNull(screen.originAspectRatio)
        assertFalse(screen.outputLive)
        screen.settle(targetAspectRatio = null, targetHasVideo = true)
        assertTrue(screen.quietBlack.value)

        val aspectBefore = screen.restoreHandover(snapshot!!)
        screen.settle(targetAspectRatio = aspectBefore, targetHasVideo = true)

        assertEquals(16.0 / 9.0, aspectBefore!!, 0.0001)
        assertEquals(ScreenFrame.Target, screen.screenFrame)
        assertEquals(4.0 / 3.0, screen.originAspectRatio!!, 0.0001)
        assertFalse(screen.quietBlack.value)
    }

    @Test
    fun `没有可恢复画面时交接不留下快照`() {
        val screen = screen()

        val snapshot = screen.beginHandover(capture = false, currentAspectRatio = 16.0 / 9.0)

        assertNull(snapshot)
        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertFalse(screen.outputLive)
        screen.settle(targetAspectRatio = null, targetHasVideo = true)
        assertTrue(screen.quietBlack.value)
    }

    @Test
    fun `clear 回到没有代际的默认画面`() {
        val screen = screen()
        screen.beginFirst()
        screen.showTargetFrame()
        screen.noteOutputLive(atMillis = 5)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertTrue(screen.picturePlacement.value.showsPicture)

        screen.clear()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        assertEquals(ScreenFrame.None, screen.screenFrame)
        assertNull(screen.originAspectRatio)
        assertFalse(screen.holdBlack)
        assertFalse(screen.quietBlack.value)
        assertFalse(screen.outputLive)
        assertNull(screen.outputLiveAtMillis)
        assertFalse(screen.picturePlacement.value.showsPicture)
        assertTrue(screen.picturePlacement.value.blackLayer)
        assertEquals(1L, screen.frameDiscards.value)
    }

    @Test
    fun `摆放输入事实提交容器几何与方向等待`() {
        val screen = screen()
        screen.beginFirst()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        screen.onPlacementFacts(1600, 1200, orientationPending = false)

        val viewport = screen.picturePlacement.value.viewport
        assertEquals(1600f, viewport.width, 0.01f)
        assertEquals(900f, viewport.height, 0.01f)
        assertEquals(150f, viewport.top, 0.01f)
        assertTrue(screen.picturePlacement.value.blackLayer)

        screen.onPlacementFacts(1600, 1200, orientationPending = true)
        assertTrue(screen.picturePlacement.value.orientationPending)
        assertTrue(screen.picturePlacement.value.blackLayer)
    }

    @Test
    fun `载体帧在本次加载确认出画面前不采纳`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = false, originAspectRatio = null, quietBlack = true)
        screen.onPlacementFacts(1600, 900, orientationPending = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        val adopt = screen.onCarrierFramePresented(
            laidOutWidth = 1600,
            laidOutHeight = 900,
            active = true,
            mediaLoaded = true,
            switching = true,
            targetAspectRatio = 16.0 / 9.0,
            viewportApplied = true,
        )

        assertFalse(adopt)
        assertFalse(screen.outputLive)
    }

    @Test
    fun `暂停态切集在确认到达后采纳早到的载体帧`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = false, originAspectRatio = null, quietBlack = true)
        screen.onPlacementFacts(1600, 900, orientationPending = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertFalse(
            screen.onCarrierFramePresented(1600, 900, true, true, true, 16.0 / 9.0, true),
        )
        screen.noteOutputLive(atMillis = 5)

        val adopt = screen.settleCarrierFrameAwaitingOutput(
            paused = true,
            mediaLoaded = true,
            targetAspectRatio = 16.0 / 9.0,
            viewportApplied = true,
        )

        assertTrue(adopt)
    }

    @Test
    fun `播放态切集在确认后不采纳早到帧`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = false, originAspectRatio = null, quietBlack = true)
        screen.onPlacementFacts(1600, 900, orientationPending = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)
        assertFalse(
            screen.onCarrierFramePresented(1600, 900, true, true, true, 16.0 / 9.0, true),
        )
        screen.noteOutputLive(atMillis = 5)

        val adopt = screen.settleCarrierFrameAwaitingOutput(
            paused = false,
            mediaLoaded = true,
            targetAspectRatio = 16.0 / 9.0,
            viewportApplied = true,
        )

        assertFalse(adopt)
    }

    @Test
    fun `载体帧要等比例、矩形与窗口几何都到位`() {
        val screen = screen()
        screen.beginFirst()
        screen.noteOutputLive(atMillis = 1)
        screen.onPlacementFacts(1000, 1000, orientationPending = false)
        screen.settle(targetAspectRatio = null, targetHasVideo = true)

        assertFalse(
            screen.onCarrierFramePresented(1000, 1000, true, true, false, null, true),
        )
        // 比例到了，但矩形还没按新比例提交：先不采纳。
        assertFalse(screen.onTargetAspectRatioChanged(16.0 / 9.0, true, true, true))
        // 载体布局跟上后，窗口几何没生效也不采纳。
        assertFalse(
            screen.onCarrierFramePresented(1000, 562, true, true, false, 16.0 / 9.0, false),
        )
        assertTrue(
            screen.onCarrierFramePresented(1000, 562, true, true, false, 16.0 / 9.0, true),
        )
    }

    @Test
    fun `帧早于比例到达时比例到达即采纳`() {
        val screen = screen()
        screen.beginFirst()
        screen.noteOutputLive(atMillis = 1)
        screen.onPlacementFacts(1600, 900, orientationPending = false)
        screen.settle(targetAspectRatio = null, targetHasVideo = true)
        assertFalse(
            screen.onCarrierFramePresented(1600, 900, true, true, false, null, true),
        )

        assertTrue(screen.onTargetAspectRatioChanged(16.0 / 9.0, true, true, true))
    }

    @Test
    fun `视口重设作废旧几何的帧与载体确认`() {
        val screen = screen()
        screen.beginFirst()
        screen.noteOutputLive(atMillis = 1)
        screen.onPlacementFacts(1600, 900, orientationPending = false)
        screen.settle(targetAspectRatio = null, targetHasVideo = true)
        assertFalse(
            screen.onCarrierFramePresented(1600, 900, true, true, false, null, true),
        )

        screen.onViewportGeometrySet()
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        assertEquals(1L, screen.frameDiscards.value)
        assertEquals(1L, screen.viewportGeometrySets.value)
        // 重设前的载体确认随重设作废，比例到达也不直接采纳。
        assertFalse(screen.onTargetAspectRatioChanged(16.0 / 9.0, true, true, true))
    }

    @Test
    fun `采纳目标帧会清掉等待并换成目标画面`() {
        val screen = screen()
        screen.beginSwitch(inheritOrigin = true, originAspectRatio = 4.0 / 3.0, quietBlack = false)
        screen.onPlacementFacts(1600, 900, orientationPending = false)
        screen.settle(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        screen.adoptTargetFrame(targetAspectRatio = 16.0 / 9.0, targetHasVideo = true)

        assertEquals(ScreenFrame.Target, screen.screenFrame)
        assertEquals(16.0 / 9.0, screen.picturePlacement.value.aspectRatio!!, 0.0001)
        assertTrue(screen.picturePlacement.value.showsPicture)
        assertFalse(screen.quietBlack.value)
    }
}
