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
 * 缓冲尺寸由框架按视图设置：布局变化走父类 `onSizeChanged`，由它设默认缓冲、更新图层并回调尺寸；
 * 本视图只把这些尺寸事实转给宿主，自己不改缓冲。
 *
 * 「画面已就位」的帧事实由本视图产出（[CarrierPictureFacts]）：纹理里有帧时回报，带上自己当前的
 * 视图矩形；矩形是否已按当前比例提交由宿主按自己那份摆放结论判，本视图不保存摆放的副本。
 */
class MpvTextureView(context: Context, attrs: AttributeSet? = null) :
    TextureView(context, attrs), TextureView.SurfaceTextureListener {

    var callback: Callback? = null

    /** 当前 SurfaceTexture 上的 Surface：同一块纹理只包一次，释放回调里归还。 */
    private var surface: Surface? = null
    private var texture: SurfaceTexture? = null

    /** 本视图自己持有的帧事实。 */
    private val facts = CarrierPictureFacts()

    init {
        surfaceTextureListener = this
    }

    /** 屏上不再有可显示的画面（撤帧、换目标、后台切集）或窗口几何重设：作废纹理里那一帧。 */
    fun discardFrame() {
        facts.discardFrame()
    }

    override fun onSurfaceTextureAvailable(
        surfaceTexture: SurfaceTexture,
        viewRectWidth: Int,
        viewRectHeight: Int,
    ) {
        // 新建的纹理里还没有帧：挂上后要等下一帧。
        facts.discardFrame()
        callback?.onSurfaceReady(surfaceOf(surfaceTexture), viewRectWidth, viewRectHeight)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 挂到窗口：宿主记下这块视图，屏上没有画面时用它作废已收到的帧。
        callback?.onViewAttached(this)
    }

    /**
     * 布局变化：父类已按新视图尺寸设好默认缓冲并更新图层，这里先作废旧矩形下渲染的帧，再把新矩形转给宿主。
     * 作废发生在宿主写新窗口尺寸之前，重绘的帧才不会被一并作废（ADR-0055、ADR-0058）。
     */
    override fun onSurfaceTextureSizeChanged(
        surfaceTexture: SurfaceTexture,
        viewRectWidth: Int,
        viewRectHeight: Int,
    ) {
        facts.discardFrame()
        callback?.onViewRectChanged(viewRectWidth, viewRectHeight)
    }

    /** 每来一帧都重算一次「画面已就位」：作废之后的第一帧就是撤黑的那一帧。 */
    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        facts.markFrame()
        publishPresented()
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        // 纹理销毁：纹理里的帧不再算数，重建后由纹理可用那一次等下一帧。
        facts.discardFrame()
        callback?.onSurfaceReleased()
        // 分离是异步投递到视频输出线程的，这里不等它跑完：等会阻塞界面线程数百毫秒。
        // libmpv 在 attachSurface 时自己持有窗口引用，归还这层包装不会提前释放底层窗口，
        // 真正的窗口归还发生在 detachSurface 执行时；返回 true 表示 SurfaceTexture 由 TextureView 释放。
        releaseSurface()
        return true
    }

    /**
     * 有帧就回报宿主，带上视图此刻的矩形。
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

    private fun releaseSurface() {
        surface?.release()
        surface = null
        texture = null
    }

    interface Callback {
        /** Surface 就绪：[viewRectWidth]/[viewRectHeight] 是视图此刻的矩形，窗口尺寸按它下发一次。 */
        fun onSurfaceReady(surface: Surface, viewRectWidth: Int, viewRectHeight: Int)

        /** 画面视图矩形（像素）变化：窗口尺寸要按新矩形重设一次。 */
        fun onViewRectChanged(viewRectWidth: Int, viewRectHeight: Int)

        fun onSurfaceReleased()

        /** 画面载体挂到窗口：宿主据此记下它，用于作废屏上已没有的画面。 */
        fun onViewAttached(view: MpvTextureView)

        /**
         * 画面已就位：纹理里有帧；[viewRectWidth]/[viewRectHeight] 是视图此刻的矩形，
         * 矩形是否已按当前比例提交由宿主判。每出一个帧都回报一次；宿主据此撤黑。
         */
        fun onPicturePresented(viewRectWidth: Int, viewRectHeight: Int)
    }
}
