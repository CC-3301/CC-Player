package com.cc3301.ccplayer.playback

/**
 * 画面载体自己持有的画面事实：视频显示尺寸、缓冲钉住尺寸与钉住之后的帧。
 *
 * 「画面已就位」的三条事实里，帧与缓冲取自这里；视图矩形的提交与否由控制层按自己那份摆放结论判，
 * 载体不保存摆放的副本。视频显示尺寸与帧归属当前会话——换目标只作废帧并记下本会话尺寸未到，
 * 缓冲钉住保留，尺寸真变时才重新钉一次；纹理销毁或换成新纹理时缓冲钉住与帧一并作废。
 *
 * 缓冲只在屏上没有可显示画面时重设：正在出帧时重新分配，屏上就抽动一帧。
 */
class CarrierPictureFacts {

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

    /** 屏上已有画面：当前纹理钉过缓冲，且钉住之后来过帧。 */
    val showingFrame: Boolean
        get() = pinnedBufferSize != null && frameAfterPin

    /**
     * 采纳下一帧之前缓冲要先重设：钉住尺寸与视频显示尺寸不一致。
     *
     * 屏上已有画面也不能跳过这一步：切集沿用旧帧时没有撤帧时机，不在这里重设，
     * 新目标的帧就整集按上一集的几何渲染。重设作废已来的那一帧，下一帧才重新成立。
     */
    val bufferNeedsRepin: Boolean
        get() = pinnedBufferSize != videoDisplaySize

    /**
     * 此刻「画面已就位」是否成立：缓冲已按视频显示尺寸钉住、纹理在钉住之后来过帧。
     * 视图矩形是否已按当前比例提交由控制层判，这里不持有摆放的副本。
     */
    val presented: Boolean
        get() {
            val size = videoDisplaySize ?: return false
            return sessionSizeKnown && frameAfterPin && pinnedBufferSize == size
        }

    /**
     * 视频显示尺寸到达，返回缓冲此刻要不要重设。
     *
     * 屏上已有画面时只记录：重设就是把正在出帧的缓冲重新分配一次，屏上会抽动一帧。
     * 屏上没有画面时，缓冲与这个尺寸不一致才钉一次，一致不重钉。
     */
    fun setVideoDisplaySize(next: VideoDisplaySize): Boolean {
        sessionSizeKnown = true
        videoDisplaySize = next
        return !showingFrame && pinnedBufferSize != next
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
}
