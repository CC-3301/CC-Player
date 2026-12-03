package com.cc3301.ccplayer.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.view.Surface
import android.view.TextureView
import com.cc3301.ccplayer.playback.PictureViewport
import com.cc3301.ccplayer.playback.PresentedFrame
import com.cc3301.ccplayer.playback.VideoDisplaySize
import com.cc3301.ccplayer.playback.pictureViewportCommitted

/**
 * 播放画面载体：把 TextureView 的 Surface 生命周期转给播放引擎，本身不做渲染。
 *
 * Surface 由应用进程持有，窗口不可见时不销毁，因此退到后台不更换窗口句柄、不重建视频输出。
 * 只有视图真正离开窗口、SurfaceTexture 被释放时才上报释放。
 *
 * 缓冲尺寸钉在视频显示尺寸：播放核心的视口也取这份尺寸，采样是一比一，清晰度始终是视频显示分辨率。
 *
 * 「画面已就位」由本视图产出（[PresentedFrame]）：视图矩形已按当前比例提交、缓冲已按视频显示尺寸钉住、
 * 纹理在钉住之后收到过至少一帧。三条都取本视图自己持有的事实，不依赖播放核心的任何回报。
 */
class MpvTextureView(context: Context, attrs: AttributeSet? = null) :
    TextureView(context, attrs), TextureView.SurfaceTextureListener {

    var callback: Callback? = null

    /** 当前 SurfaceTexture 上的 Surface：同一块纹理只包一次，释放回调里归还。 */
    private var surface: Surface? = null
    private var texture: SurfaceTexture? = null

    /** 视频显示尺寸：缓冲按它分配，视图尺寸变化改不回来。 */
    private var videoDisplayWidth = 0
    private var videoDisplayHeight = 0

    /** 画面摆放给出的当前视图矩形：布局尺寸与它一致才算已提交。 */
    private var pictureViewport: PictureViewport? = null

    /** 设上当前纹理的默认缓冲尺寸：纹理不在或还没设过时为零。 */
    private var pinnedBufferWidth = 0
    private var pinnedBufferHeight = 0

    /** 当前纹理在钉住之后收到过帧。 */
    private var frameAfterPin = false

    init {
        surfaceTextureListener = this
    }

    /**
     * 作废纹理里已有的帧：屏上那一帧不再算数（撤帧、换目标）。
     * 作废之后要等下一帧进来才可能重新成立「画面已就位」。
     */
    fun discardFrames() {
        frameAfterPin = false
    }

    /** 摆放给出当前画面视图矩形：视图按它布局。 */
    fun setPictureViewport(viewport: PictureViewport) {
        if (viewport == pictureViewport) return
        pictureViewport = viewport
        publishPresented()
    }

    /** 把缓冲尺寸钉在视频显示尺寸上并回报宿主：同一尺寸重复推送不再碰 SurfaceTexture。 */
    fun setVideoDisplaySize(width: Int, height: Int) {
        if (width == videoDisplayWidth && height == videoDisplayHeight) return
        videoDisplayWidth = width
        videoDisplayHeight = height
        if (applyVideoDisplaySize()) {
            // 换成新尺寸是一次新的钉住：帧要在这个尺寸下重新来过。
            frameAfterPin = false
            callback?.onBufferPinned(VideoDisplaySize(width, height))
        }
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        // 新建的纹理没有设上的缓冲也没有帧：挂上就改回视频显示尺寸（已知时）并回报。
        pinnedBufferWidth = 0
        pinnedBufferHeight = 0
        frameAfterPin = false
        if (applyVideoDisplaySize()) {
            callback?.onBufferPinned(VideoDisplaySize(videoDisplayWidth, videoDisplayHeight))
        }
        callback?.onSurfaceReady(surfaceOf(surfaceTexture))
    }

    /**
     * 布局变化：不调用父类实现。
     *
     * 父类会把默认缓冲尺寸改成视图宽高，再触发一次缓冲重分配；视口固定为视频尺寸之后，
     * 这等于每次转屏都让播放核心的缓冲重分配一次，而暂停态没有新帧，重分配后屏上是空的或按旧内容被拉伸。
     * 这里只按视频尺寸重新钉住缓冲、重绘视图，再让图层按新视图尺寸重建一次。
     */
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        // 只重新钉住缓冲：尺寸没变，不是一次新的钉住事实，不回报。
        applyVideoDisplaySize()
        invalidate()
        forceLayerRefresh()
        // 视图尺寸换了：矩形是否已按摆放给出的比例提交要重判一次。
        publishPresented()
    }

    /**
     * 让图层按当前视图尺寸重建一次。
     *
     * 跳过父类就没有人调 TextureView 的私有 updateLayer()，图层的待更新标记一直是 false，
     * 下一帧绘制不会重建图层，画面停在旧尺寸上。
     * onVisibilityChanged 在可见时内部会调 updateLayerAndInvalidate()，是唯一能从外部触发的入口：
     * 切走再切回之间不让出主线程，下一帧绘制前已恢复原可见性，画面不出现可见空档。
     * 宿主用 INVISIBLE 表达「离开播放页仍在播」，切回后恢复原值。
     */
    private fun forceLayerRefresh() {
        val original = visibility
        setVisibility(INVISIBLE)
        setVisibility(VISIBLE)
        if (original != VISIBLE) setVisibility(original)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 挂到窗口是宿主推送视频显示尺寸的时机：此前这块视图还没有窗口。
        callback?.onViewAttached(this)
    }

    /** 视图尺寸变化不是新事实：矩形的提交与否按布局尺寸判，不转发这条通知。 */
    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) = Unit

    /** 每来一帧都重算一次「画面已就位」：钉住之后的第一帧就是撤黑的那一帧。 */
    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        frameAfterPin = true
        publishPresented()
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        // 纹理销毁：钉住事实发布为空，设上的缓冲尺寸与纹理里的帧也不再算数；
        // 重建后由纹理可用那一次重新发布尺寸。
        pinnedBufferWidth = 0
        pinnedBufferHeight = 0
        frameAfterPin = false
        callback?.onBufferPinned(null)
        callback?.onSurfaceReleased()
        // 分离是异步投递到视频输出线程的，这里不等它跑完：等会阻塞界面线程数百毫秒。
        // libmpv 在 attachSurface 时自己持有窗口引用，归还这层包装不会提前释放底层窗口，
        // 真正的窗口归还发生在 detachSurface 执行时；返回 true 表示 SurfaceTexture 由 TextureView 释放。
        releaseSurface()
        return true
    }

    /**
     * 事实有变化就重算「画面已就位」，成立时回报宿主。
     * 只在成立时回报：黑底是默认状态，不成立不需要宿主知道。
     */
    private fun publishPresented() {
        val viewport = pictureViewport ?: return
        val presented = PresentedFrame(
            viewportCommitted = pictureViewportCommitted(viewport, width, height),
            bufferPinned = bufferPinnedAtVideoDisplaySize(),
            frameAfterPin = frameAfterPin,
        )
        if (presented.presented) callback?.onPicturePresented()
    }

    /**
     * 缓冲已按视频显示尺寸钉住：设上当前纹理的缓冲尺寸就是视频显示尺寸。
     * 纹理不在、视频尺寸未知或还没设过时都为假。
     */
    private fun bufferPinnedAtVideoDisplaySize(): Boolean =
        surfaceTexture != null &&
            videoDisplayWidth > 0 &&
            videoDisplayHeight > 0 &&
            pinnedBufferWidth == videoDisplayWidth &&
            pinnedBufferHeight == videoDisplayHeight

    /** 把默认缓冲设回视频显示尺寸；纹理不在或尺寸未知时不设，返回是否真的设过。 */
    private fun applyVideoDisplaySize(): Boolean {
        if (videoDisplayWidth <= 0 || videoDisplayHeight <= 0) return false
        val target = surfaceTexture ?: return false
        target.setDefaultBufferSize(videoDisplayWidth, videoDisplayHeight)
        pinnedBufferWidth = videoDisplayWidth
        pinnedBufferHeight = videoDisplayHeight
        return true
    }

    /**
     * 当前这块纹理的缓冲钉住尺寸；纹理不在或视频显示尺寸未知时为空。
     * 引擎重新可用时宿主据此补报当前事实，存活的 Surface 补挂后照常下发视口。
     */
    fun currentPinnedDisplaySize(): VideoDisplaySize? {
        if (surfaceTexture == null) return null
        if (videoDisplayWidth <= 0 || videoDisplayHeight <= 0) return null
        return VideoDisplaySize(videoDisplayWidth, videoDisplayHeight)
    }

    private fun surfaceOf(surfaceTexture: SurfaceTexture): Surface {
        val existing = surface
        if (existing != null && texture === surfaceTexture) return existing
        releaseSurface()
        texture = surfaceTexture
        return Surface(surfaceTexture).also { surface = it }
    }

    private fun releaseSurface() {
        surface?.release()
        surface = null
        texture = null
    }

    interface Callback {
        fun onSurfaceReady(surface: Surface)

        fun onSurfaceReleased()

        /** 画面载体挂到窗口：宿主据此把视频显示尺寸推给它。 */
        fun onViewAttached(view: MpvTextureView)

        /**
         * 缓冲已按 [size] 设上当前纹理；[size] 为空表示纹理已销毁，当前没有钉住的缓冲。
         * 宿主转给播放核心，视口写入按投递顺序排在它之后。
         */
        fun onBufferPinned(size: VideoDisplaySize?)

        /**
         * 画面已就位：视图矩形已按当前比例提交、缓冲已钉在视频显示尺寸、纹理在钉住之后来过帧。
         * 每出一个满足条件的帧就回报一次；宿主据此撤黑。
         */
        fun onPicturePresented()
    }
}
