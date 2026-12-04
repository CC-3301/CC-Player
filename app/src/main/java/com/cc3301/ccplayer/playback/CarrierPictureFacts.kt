package com.cc3301.ccplayer.playback

/**
 * 画面载体自己持有的画面事实：摆放给出的视图矩形、视频显示尺寸、缓冲钉住尺寸与钉住之后的帧。
 *
 * 「画面已就位」的三条事实全部取自这里，不依赖播放核心的回报。
 * 视图矩形不跨会话保留，每次布局都按摆放结论重新提交；视频显示尺寸与帧归属当前会话——
 * 换目标只作废帧并记下本会话尺寸未到，缓冲钉住保留，尺寸真变时才重新钉一次；
 * 纹理销毁或换成新纹理时缓冲钉住与帧一并作废。
 */
class CarrierPictureFacts {

    /** 摆放给出的当前视图矩形：视图按它布局，尺寸一致才算已提交。 */
    var viewport: PictureViewport? = null
        private set

    /** 宿主推送的视频显示尺寸：缓冲按它钉住。 */
    var videoDisplaySize: VideoDisplaySize? = null
        private set

    /** 本会话的视频显示尺寸已经到达；换目标后到它到达之前不拿上一个目标的尺寸顶替。 */
    var sessionSizeKnown = false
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
     * 到达即清掉「本会话尺寸未到」，同尺寸重进也算到达；只有值变化才是新事实，
     * 值没变不碰缓冲——再设一次等于把正在出帧的缓冲重新分配一次，屏上就是抽动一帧。
     */
    fun setVideoDisplaySize(next: VideoDisplaySize): Boolean {
        sessionSizeKnown = true
        if (next == videoDisplaySize) return false
        videoDisplaySize = next
        return true
    }

    /** 缓冲已按 [size] 钉上当前纹理：重新钉住一律作废上一帧，等这个尺寸下的下一帧。 */
    fun markPinned(size: VideoDisplaySize) {
        frameAfterPin = false
        pinnedBufferSize = size
    }

    /**
     * 作废钉住之后的帧并记下本会话尺寸未到：屏上不再有可显示的画面（撤帧、换目标、后台切集）。
     * 缓冲钉住保留；本会话的尺寸到达之前不算已就位，之后要等下一帧才可能重新成立。
     */
    fun discardFrame() {
        frameAfterPin = false
        sessionSizeKnown = false
    }

    /**
     * 纹理销毁或换成新纹理：设上的缓冲尺寸与纹理里的帧一并作废，等新纹理建立后按已知尺寸再钉一次。
     * 视频显示尺寸属于会话，不随纹理作废。
     */
    fun textureReplaced() {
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
            bufferPinned = sessionSizeKnown &&
                pinnedBufferSize != null &&
                pinnedBufferSize == videoDisplaySize,
            frameAfterPin = frameAfterPin,
        ).presented
}
