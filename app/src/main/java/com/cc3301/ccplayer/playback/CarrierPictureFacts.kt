package com.cc3301.ccplayer.playback

/**
 * 画面载体自己持有的画面事实：摆放给出的视图矩形、视频显示尺寸、缓冲钉住尺寸与钉住之后的帧。
 *
 * 「画面已就位」的三条事实全部取自这里，不依赖播放核心的回报。
 * 视图矩形不跨会话保留，每次布局都按摆放结论重新提交；换目标只作废钉住之后的帧，
 * 缓冲钉住保留，只有视频显示尺寸真变时才在新尺寸上重新钉一次；纹理销毁时缓冲钉住与帧一并作废。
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
     * 只有值变化才算新事实：同尺寸重进时缓冲还钉在这个尺寸上，再设一次
     * 等于把正在出帧的缓冲重新分配一次，屏上就是抽动一帧。
     */
    fun setVideoDisplaySize(next: VideoDisplaySize): Boolean {
        if (next == videoDisplaySize) return false
        videoDisplaySize = next
        return true
    }

    /** 缓冲已按 [size] 钉上当前纹理：换成新尺寸是一次新的钉住，帧要在这个尺寸下重新来过。 */
    fun markPinned(size: VideoDisplaySize) {
        if (size != pinnedBufferSize) frameAfterPin = false
        pinnedBufferSize = size
    }

    /**
     * 作废钉住之后的帧：屏上不再有可显示的画面（撤帧、换目标、后台切集）。
     * 缓冲钉住保留，作废之后要等下一帧才可能重新成立。
     */
    fun discardFrame() {
        frameAfterPin = false
    }

    /** 纹理销毁或换成新纹理：设上的缓冲尺寸与纹理里的帧一并作废。 */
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
