package com.cc3301.ccplayer.playback

/**
 * 画面载体自己持有的画面事实：摆放给出的视图矩形、视频显示尺寸、缓冲钉住尺寸与钉住之后的帧。
 *
 * 「画面已就位」的三条事实全部取自这里，不依赖播放核心的回报。
 * 视图矩形不跨会话保留，每次布局都按摆放结论重新提交；换目标时缓冲钉住与帧一并作废，
 * 之后要等当前会话的尺寸上报重新钉住，不拿上一个目标的尺寸顶替。
 */
class CarrierPictureFacts {

    /** 摆放给出的当前视图矩形：视图按它布局，尺寸一致才算已提交。 */
    var viewport: PictureViewport? = null
        private set

    /** 宿主推送的视频显示尺寸：缓冲按它钉住。 */
    var videoDisplaySize: VideoDisplaySize? = null
        private set

    /** 当前纹理上钉住的缓冲尺寸；纹理不在、还没钉过或已作废时为空。 */
    var pinnedBufferSize: VideoDisplaySize? = null
        private set

    /** 当前纹理在钉住之后收到过帧。 */
    var frameAfterPin = false
        private set

    /** 提交摆放给出的视图矩形，返回是否变化。 */
    fun setViewport(next: PictureViewport): Boolean {
        if (next == viewport) return false
        viewport = next
        return true
    }

    /**
     * 宿主推送视频显示尺寸，返回是否需要重新钉住。
     * 尺寸值与「已钉住」分开判：作废之后即使值没变也要重新钉一次，
     * 同一尺寸重进时控制层不会再发新值。
     */
    fun setVideoDisplaySize(next: VideoDisplaySize): Boolean {
        if (next == videoDisplaySize && pinnedBufferSize == next) return false
        videoDisplaySize = next
        return true
    }

    /** 缓冲已按 [size] 钉上当前纹理：换成新尺寸是一次新的钉住，帧要在这个尺寸下重新来过。 */
    fun markPinned(size: VideoDisplaySize) {
        if (size != pinnedBufferSize) frameAfterPin = false
        pinnedBufferSize = size
    }

    /**
     * 作废缓冲钉住与钉住之后的帧：纹理销毁，或屏上不再有可显示的画面（撤帧、换目标）。
     * 作废之后要等当前会话的尺寸上报重新钉住，再等自己的第一帧。
     */
    fun clearPinned() {
        pinnedBufferSize = null
        frameAfterPin = false
    }

    /** 纹理收到一帧。 */
    fun markFrame() {
        frameAfterPin = true
    }

    /** 此刻「画面已就位」是否成立；[laidOutWidth]/[laidOutHeight] 是视图当前的布局尺寸。 */
    fun presented(laidOutWidth: Int, laidOutHeight: Int): Boolean =
        PresentedFrame(
            viewportCommitted = viewport?.let {
                pictureViewportCommitted(it, laidOutWidth, laidOutHeight)
            } == true,
            bufferPinned = pinnedBufferSize != null && pinnedBufferSize == videoDisplaySize,
            frameAfterPin = frameAfterPin,
        ).presented
}
