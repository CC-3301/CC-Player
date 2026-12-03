package com.cc3301.ccplayer.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.view.Surface
import android.view.TextureView

/**
 * 播放画面载体：把 TextureView 的 Surface 生命周期转给播放引擎，本身不做渲染。
 *
 * Surface 由应用进程持有，窗口不可见时不销毁，因此退到后台不更换窗口句柄、不重建视频输出。
 * 只有视图真正离开窗口、SurfaceTexture 被释放时才上报释放。
 *
 * 缓冲尺寸钉在视频显示尺寸：播放核心的视口也取这份尺寸，采样是一比一，清晰度始终是视频显示分辨率。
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

    /** 已回报的缓冲钉住尺寸与纹理：同一块纹理同一尺寸不重复回报。 */
    private var pinnedTexture: SurfaceTexture? = null
    private var pinnedWidth = 0
    private var pinnedHeight = 0

    init {
        surfaceTextureListener = this
    }

    /** 把缓冲尺寸钉在视频显示尺寸上：同一尺寸重复推送不再碰 SurfaceTexture。 */
    fun setVideoDisplaySize(width: Int, height: Int) {
        if (width == videoDisplayWidth && height == videoDisplayHeight) return
        videoDisplayWidth = width
        videoDisplayHeight = height
        applyVideoDisplaySize()
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        // 新建的纹理默认缓冲也是视图尺寸：挂上就改回视频显示尺寸（已知时）。
        applyVideoDisplaySize()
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
        applyVideoDisplaySize()
        invalidate()
        forceLayerRefresh()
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

    /**
     * 视图尺寸与逐帧通知不转发：缓冲钉在视频尺寸、重绘时机由控制层与框架自己定，
     * 界面层不再为这两条通知做事。
     */
    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        callback?.onSurfaceReleased()
        // 分离是异步投递到视频输出线程的，这里不等它跑完：等会阻塞界面线程数百毫秒。
        // libmpv 在 attachSurface 时自己持有窗口引用，归还这层包装不会提前释放底层窗口，
        // 真正的窗口归还发生在 detachSurface 执行时；返回 true 表示 SurfaceTexture 由 TextureView 释放。
        releaseSurface()
        return true
    }

    /** 把默认缓冲设回视频显示尺寸并回报宿主；纹理不在或尺寸未知时不动。 */
    private fun applyVideoDisplaySize() {
        if (videoDisplayWidth <= 0 || videoDisplayHeight <= 0) return
        val target = surfaceTexture ?: return
        target.setDefaultBufferSize(videoDisplayWidth, videoDisplayHeight)
        // 同一块纹理同一尺寸只回报一次；纹理刚建好时缓冲还是视图尺寸，这一次也要回报。
        if (pinnedTexture === target && pinnedWidth == videoDisplayWidth && pinnedHeight == videoDisplayHeight) return
        pinnedTexture = target
        pinnedWidth = videoDisplayWidth
        pinnedHeight = videoDisplayHeight
        callback?.onBufferPinned(videoDisplayWidth, videoDisplayHeight)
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

        /** 缓冲已按该尺寸设上当前纹理：宿主转给播放核心，视口下发排在它之后。 */
        fun onBufferPinned(width: Int, height: Int)
    }
}
