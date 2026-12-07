package com.cc3301.ccplayer.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.util.AttributeSet
import android.view.Surface
import android.view.TextureView
import com.cc3301.ccplayer.playback.CarrierPictureFacts

/**
 * 播放画面载体：把 TextureView 的 Surface 生命周期转给播放引擎，本身不做渲染。
 *
 * Surface 由应用进程持有，窗口不可见时不销毁，因此退到后台不更换窗口句柄、不重建视频输出。
 * 只有视图真正离开窗口、SurfaceTexture 被释放时才上报释放。
 *
 * 缓冲几何由播放核心写：本视图只在纹理挂上后按当时的布局宽高设一次初始缓冲（挂上时宽高为零则等
 * 第一次有效布局宽高补设），之后不再写，也不持有尺寸与「缓冲钉住」这类事实。
 *
 * 「画面已就位」的帧事实由本视图产出（[CarrierPictureFacts]）：纹理里有帧时回报，带上自己当前的
 * 布局宽高；矩形是否已按当前比例提交由宿主按自己那份摆放结论判，本视图不保存摆放的副本。
 */
class MpvTextureView(context: Context, attrs: AttributeSet? = null) :
    TextureView(context, attrs), TextureView.SurfaceTextureListener {

    var callback: Callback? = null

    /** 当前 SurfaceTexture 上的 Surface：同一块纹理只包一次，释放回调里归还。 */
    private var surface: Surface? = null
    private var texture: SurfaceTexture? = null

    /** 初始缓冲是否已设：纹理新建时缓冲是 1×1，只在挂上后设一次，纹理销毁时复位。 */
    private var initialBufferSized = false

    /** 本视图自己持有的帧事实。 */
    private val facts = CarrierPictureFacts()

    init {
        surfaceTextureListener = this
    }

    /** 屏上不再有可显示的画面（撤帧、换目标、后台切集）或播放核心重设视口：作废纹理里那一帧。 */
    fun discardFrame() {
        facts.discardFrame()
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        // 新建的纹理里还没有帧：挂上后要等下一帧。
        facts.discardFrame()
        // 先按布局宽高设初始缓冲，再交给播放核心：核心初始化时读到的就不是默认的 1×1。
        applyInitialBufferSize(surfaceTexture, width, height)
        callback?.onSurfaceReady(surfaceOf(surfaceTexture))
    }

    /**
     * 布局变化：不调用父类实现。
     *
     * 父类会把默认缓冲尺寸改成视图宽高，再触发一次缓冲重分配，等于给播放核心视口加回第二个写者。
     * 纹理挂上时宽高还是零的话，这里补设这一次初始缓冲；之后只重绘视图，再让图层按新视图尺寸重建一次。
     */
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        // 纹理先于布局挂上时宽高还是零：等布局给出宽高后补设这一次初始缓冲。
        texture?.let { applyInitialBufferSize(it, width, height) }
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
        // 挂到窗口：宿主记下这块视图，屏上没有画面时用它作废已收到的帧。
        callback?.onViewAttached(this)
    }

    /**
     * 缓冲几何变化：变化之前渲染的那一帧不属于新几何，作废已有帧。
     *
     * 不转发给宿主，也不改布局事实：视图矩形与摆放不随缓冲尺寸变化。
     */
    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        facts.discardFrame()
    }

    /** 每来一帧都重算一次「画面已就位」：作废之后的第一帧就是撤黑的那一帧。 */
    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        facts.markFrame()
        publishPresented()
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        // 纹理销毁：纹理里的帧不再算数，重建后由纹理可用那一次等下一帧。
        facts.discardFrame()
        // 新纹理会重建，初始缓冲要重新设一次。
        initialBufferSized = false
        callback?.onSurfaceReleased()
        // 分离是异步投递到视频输出线程的，这里不等它跑完：等会阻塞界面线程数百毫秒。
        // libmpv 在 attachSurface 时自己持有窗口引用，归还这层包装不会提前释放底层窗口，
        // 真正的窗口归还发生在 detachSurface 执行时；返回 true 表示 SurfaceTexture 由 TextureView 释放。
        releaseSurface()
        return true
    }

    /**
     * 有帧就回报宿主，带上视图此刻的布局宽高。
     * 只在有帧时回报：黑底是默认状态，没有帧不需要宿主知道。
     */
    private fun publishPresented() {
        if (!facts.hasFrame) return
        callback?.onPicturePresented(width, height)
    }

    private fun surfaceOf(surfaceTexture: SurfaceTexture): Surface {
        val existing = surface
        if (existing != null && texture === surfaceTexture) return existing
        releaseSurface()
        texture = surfaceTexture
        return Surface(surfaceTexture).also { surface = it }
    }

    /**
     * 按布局宽高设一次初始缓冲尺寸。
     *
     * 纹理新建时缓冲是 1×1，播放核心按它出首帧，屏上把这一个像素拉满。宽高有一个不为正就不设，
     * 等下一次布局补齐；设成之后不再设，之后缓冲几何由播放核心的视口决定。
     */
    private fun applyInitialBufferSize(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        if (initialBufferSized || width <= 0 || height <= 0) return
        surfaceTexture.setDefaultBufferSize(width, height)
        initialBufferSized = true
    }

    private fun releaseSurface() {
        surface?.release()
        surface = null
        texture = null
    }

    interface Callback {
        fun onSurfaceReady(surface: Surface)

        fun onSurfaceReleased()

        /** 画面载体挂到窗口：宿主据此记下它，用于作废屏上已没有的画面。 */
        fun onViewAttached(view: MpvTextureView)

        /**
         * 画面已就位：纹理里有帧；[laidOutWidth]/[laidOutHeight] 是视图此刻的布局宽高，
         * 矩形是否已按当前比例提交由宿主判。每出一个帧、每次布局变化都回报一次；宿主据此撤黑。
         */
        fun onPicturePresented(laidOutWidth: Int, laidOutHeight: Int)
    }
}
