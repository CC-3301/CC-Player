package com.cc3301.ccplayer.playback

/**
 * 画面载体自己持有的画面事实：摆放给出的视图矩形、视频显示尺寸、缓冲钉住尺寸与钉住之后的帧。
 *
 * 「画面已就位」的三条事实全部取自这里，不依赖播放核心的回报。
 * 视图矩形每次布局都按摆放结论重新提交，跨会话没有副本；换目标时缓冲钉住与帧一并作废，
 * 新目标从与首次进入相同的起点重建，不继承上一目标的几何。
 */
class CarrierPictureFacts {

    /** 摆放给出的当前视图矩形：视图按它布局，尺寸一致才算已提交。 */
    var viewport: PictureViewport? = null
        private set

    /** 宿主推送的视频显示尺寸：缓冲按它钉住。 */
    var videoDisplaySize: VideoDisplaySize? = null
        private set

    /** 当前纹理上钉住的缓冲尺寸；纹理不在或还没钉过时为空。 */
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

    /** 宿主推送视频显示尺寸，返回是否变化；同一尺寸不是新事实。 */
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

    /** 纹理销毁：没有钉住的缓冲，纹理里的帧也不再算数。 */
    fun clearPinned() {
        pinnedBufferSize = null
        frameAfterPin = false
    }

    /** 纹理收到一帧。 */
    fun markFrame() {
        frameAfterPin = true
    }

    /** 屏上没有可显示的画面：缓冲钉住与帧一并作废，重新钉住之后要等新目标自己的帧。 */
    fun discard() {
        pinnedBufferSize = null
        frameAfterPin = false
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
