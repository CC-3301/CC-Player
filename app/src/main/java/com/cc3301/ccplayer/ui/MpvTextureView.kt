package com.cc3301.ccplayer.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.view.Surface
import android.view.TextureView
import com.cc3301.ccplayer.playback.CarrierPictureFacts
import com.cc3301.ccplayer.playback.VideoDisplaySize

/**
 * 播放画面载体：把 TextureView 的 Surface 生命周期转给播放引擎，本身不做渲染。
 *
 * Surface 由应用进程持有，窗口不可见时不销毁，因此退到后台不更换窗口句柄、不重建视频输出。
 * 只有视图真正离开窗口、SurfaceTexture 被释放时才上报释放。
 *
 * 缓冲尺寸钉在视频显示尺寸：播放核心的视口也取这份尺寸，采样是一比一，清晰度始终是视频显示分辨率。
 *
 * 「画面已就位」的帧与缓冲事实由本视图产出（[CarrierPictureFacts]）：缓冲已按视频显示尺寸钉住、
 * 纹理在钉住之后收到过至少一帧，回报时带上自己当前的布局宽高；矩形是否已按当前比例提交由宿主
 * 按自己那份摆放结论判，本视图不保存摆放的副本。两条事实都不依赖播放核心的任何回报。
 */
class MpvTextureView(context: Context, attrs: AttributeSet? = null) :
    TextureView(context, attrs), TextureView.SurfaceTextureListener {

    var callback: Callback? = null

    /** 当前 SurfaceTexture 上的 Surface：同一块纹理只包一次，释放回调里归还。 */
    private var surface: Surface? = null
    private var texture: SurfaceTexture? = null

    /** 本视图自己持有的画面事实：视频显示尺寸、缓冲钉住与帧。 */
    private val facts = CarrierPictureFacts()

    init {
        surfaceTextureListener = this
    }

    /**
     * 屏上不再有可显示的画面（撤帧、换目标、后台切集）：作废纹理里那一帧，并记下本会话尺寸未到。
     * 缓冲钉住与视频显示尺寸保留，不在这里重新钉缓冲——同尺寸重设就是把正在出帧的缓冲重新分配一次。
     * 本会话的尺寸到达之前不算已就位；尺寸真变时由宿主推下新尺寸，那一次才重新钉住。
     */
    fun discardFrame() {
        facts.discardFrame()
    }

    /**
     * 视频显示尺寸推下来：屏上没有可显示画面、且缓冲与它不一致时钉一次并回报宿主。
     * 屏上已有画面时只记进事实，不碰 SurfaceTexture——重设就是把正在出帧的缓冲重新分配一次。
     */
    fun setVideoDisplaySize(width: Int, height: Int) {
        if (!facts.setVideoDisplaySize(VideoDisplaySize(width, height))) return
        applyVideoDisplaySize()?.let { callback?.onBufferPinned(it) }
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        // 新建的纹理没有设上的缓冲也没有帧：挂上就改回视频显示尺寸（已知时）并回报。
        facts.textureReplaced()
        applyVideoDisplaySize()?.let { callback?.onBufferPinned(it) }
        callback?.onSurfaceReady(surfaceOf(surfaceTexture))
    }

    /**
     * 布局变化：不调用父类实现。
     *
     * 父类会把默认缓冲尺寸改成视图宽高，再触发一次缓冲重分配；视口固定为视频尺寸之后，
     * 这等于每次转屏都让播放核心的缓冲重分配一次，而暂停态没有新帧，重分配后屏上是空的或按旧内容被拉伸。
     * 这里只在缓冲还没钉在视频尺寸上时补钉一次，重绘视图，再让图层按新视图尺寸重建一次。
     */
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        // 缓冲还钉在视频显示尺寸上时不重设：尺寸没变不是新的钉住事实，重设会作废纹理里那一帧。
        // 屏上已有画面时迟到的不一致也不在这里补钉，留给没有画面的时刻。
        if (!facts.showingFrame && facts.pinnedBufferSize != facts.videoDisplaySize) applyVideoDisplaySize()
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

    /**
     * 每来一帧都重算一次「画面已就位」：钉住之后的第一帧就是撤黑的那一帧。
     *
     * 采纳之前缓冲必须已钉在视频显示尺寸上：切集沿用旧帧时没有撤帧时机，不在这里重设，
     * 新目标的帧就整集按上一集的几何渲染。重设发生在这一帧显示之后，屏上已有的画面不受影响；
     * 这一帧按旧缓冲几何渲染，不算数，等下一帧再采纳。
     */
    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        if (facts.bufferNeedsRepin) {
            applyVideoDisplaySize()?.let { callback?.onBufferPinned(it) }
            return
        }
        facts.markFrame()
        publishPresented()
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        // 纹理销毁：钉住事实发布为空，设上的缓冲尺寸与纹理里的帧也不再算数；
        // 重建后由纹理可用那一次重新发布尺寸。
        facts.textureReplaced()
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
        if (!facts.presented) return
        callback?.onPicturePresented(width, height)
    }

    /** 把默认缓冲设回视频显示尺寸；纹理不在或尺寸未知时不设，返回这次钉上的尺寸。 */
    private fun applyVideoDisplaySize(): VideoDisplaySize? {
        val size = facts.videoDisplaySize ?: return null
        val target = surfaceTexture ?: return null
        target.setDefaultBufferSize(size.width, size.height)
        facts.markPinned(size)
        return size
    }

    /**
     * 当前这块纹理的缓冲钉住尺寸；纹理不在或视频显示尺寸未知时为空。
     * 引擎重新可用时宿主据此补报当前事实，存活的 Surface 补挂后照常下发视口。
     */
    fun currentPinnedDisplaySize(): VideoDisplaySize? = facts.pinnedBufferSize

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
         * 画面已就位：缓冲已钉在视频显示尺寸、纹理在钉住之后来过帧；
         * [laidOutWidth]/[laidOutHeight] 是视图此刻的布局宽高，矩形是否已按当前比例提交由宿主判。
         * 每出一个满足条件的帧、每次布局变化都回报一次；宿主据此撤黑。
         */
        fun onPicturePresented(laidOutWidth: Int, laidOutHeight: Int)
    }
}
