package com.cc3301.ccplayer

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.MediaKind
import com.cc3301.ccplayer.library.mediaKindOf
import com.cc3301.ccplayer.network.SourceProtocol
import com.cc3301.ccplayer.playback.PlaybackFailure
import com.cc3301.ccplayer.playback.PlaybackState
import com.cc3301.ccplayer.playback.PicturePlacement
import com.cc3301.ccplayer.settings.OrientationMode
import com.cc3301.ccplayer.streaming.StaleSourceDiscardPolicy
import com.cc3301.ccplayer.ui.AppScreen
import com.cc3301.ccplayer.ui.OpeningHandover
import com.cc3301.ccplayer.ui.PlayerSessionOrientation
import com.cc3301.ccplayer.ui.ScreenOrientation
import com.cc3301.ccplayer.ui.screenOrientationMode

/** 导航日志的输入：界面、协议与冷启动恢复是否仍在判定。 */
internal data class PlayerHostNavigation(
    val screen: AppScreen,
    val sourcesProtocol: SourceProtocol,
    val coldStartPending: Boolean,
)

/** 播放页宿主一次同步看到的事实：界面只负责收集，规则在 [PlayerHostEffects] 里。 */
internal data class PlayerHostFacts(
    val playerVisible: Boolean,
    val playbackState: PlaybackState,
    val picturePlacement: PicturePlacement,
    val frameDiscards: Long,
    val viewportGeometrySets: Long,
    val orientationMode: OrientationMode,
    /** 当前会话比例与转屏覆盖：读自 [PlayerHostEffects.orientation]，变化时触发方向重算。 */
    val videoAspectRatio: Double?,
    val rotationOverride: ScreenOrientation?,
    val currentMedia: MediaFile?,
    val targetHasVideo: Boolean,
    val navigation: PlayerHostNavigation,
)

/**
 * 播放页宿主的平台出口：只放动作与必须回读的少量事实。
 * Activity 实现为 Android 与播放侧 adapter；测试用记录替身。
 */
internal interface PlayerHostPlatform {
    val requestedOrientation: Int
    fun setRequestedOrientation(orientation: Int)
    fun setKeepScreenOn(keepOn: Boolean)
    fun setImmersive(immersive: Boolean)
    fun log(message: String)
    fun discardStaleSources(): Boolean
    fun discardCarrierFrame()
    fun hideUntilNextFrame()
    fun showPlaybackFailed()
    fun closePlayer()
}

/**
 * 播放页宿主接线：把播放页事实变成平台副作用的规则收在一处。
 *
 * 沉浸、导航日志、常亮、退后台丢弃、画面帧作废、藏帧、方向下发、加载失败提示与退回都在这里；
 * 会话比例与转屏覆盖也归这里的 [orientation] 持有，界面只读它组装会话事实。
 */
internal class PlayerHostEffects(
    private val platform: PlayerHostPlatform,
    private val handover: OpeningHandover,
) {
    /** 本次播放的转屏覆盖与会话比例。 */
    val orientation = PlayerSessionOrientation()

    private val screenOn = ScreenOnFlag(platform::setKeepScreenOn)
    private val staleSourceDiscard = StaleSourceDiscardPolicy()
    private var entryHasNoVideo = false
    private var inPictureInPicture = false
    private var previous: PlayerHostFacts? = null
    private var latestFacts: PlayerHostFacts? = null

    /**
     * 按事实变化触发副作用：首次同步等价于各 LaunchedEffect 的首次执行，
     * 之后只在对应事实变化时动作，不重复下发。
     *
     * [foreground] 由调用方在触发时传入，不放进 facts：前台状态不属于组合期读取的事实。
     */
    fun sync(facts: PlayerHostFacts, foreground: Boolean) {
        val before = previous
        latestFacts = facts

        if (before == null || before.playerVisible != facts.playerVisible) {
            platform.setImmersive(facts.playerVisible)
        }
        if (
            before == null ||
            before.navigation != facts.navigation ||
            before.playerVisible != facts.playerVisible
        ) {
            if (!facts.navigation.coldStartPending) platform.log(navigationLine(facts))
        }

        val stateChanged = before == null || before.playbackState != facts.playbackState
        if (stateChanged) {
            screenOn.update(foreground, facts.playerVisible, facts.playbackState, inPictureInPicture)
            if (facts.playbackState != PlaybackState.Loading) {
                staleSourceDiscard.onLoadingFinished(
                    inBackground = !foreground,
                    discard = platform::discardStaleSources,
                )
            }
        }

        if (before == null || before.picturePlacement != facts.picturePlacement) {
            orientation.onVideoAspectRatio(facts.picturePlacement.aspectRatio)
        }
        if (before == null || before.frameDiscards != facts.frameDiscards) {
            platform.discardCarrierFrame()
        }
        if (before == null || before.viewportGeometrySets != facts.viewportGeometrySets) {
            platform.hideUntilNextFrame()
        }

        val orientationChanged =
            before == null ||
                before.playerVisible != facts.playerVisible ||
                before.orientationMode != facts.orientationMode ||
                before.rotationOverride != facts.rotationOverride ||
                orientation.videoAspectRatio != facts.videoAspectRatio ||
                before.currentMedia?.location != facts.currentMedia?.location ||
                before.targetHasVideo != facts.targetHasVideo
        if (orientationChanged) {
            dispatchOrientation(if (facts.playerVisible) facts.orientationMode else null, facts)
        }
        previous = facts
    }

    /** 加载失败：先提示，再只按当前入口代际的首次加载失败退回。 */
    fun onPlaybackFailure(failure: PlaybackFailure) {
        platform.showPlaybackFailed()
        if (handover.consumeInitialFailure(failure.generation, failure.firstLoad)) {
            platform.closePlayer()
        }
    }

    fun updateKeepScreenOn(foreground: Boolean, playerVisible: Boolean, state: PlaybackState) {
        screenOn.update(foreground, playerVisible, state, inPictureInPicture)
    }

    /**
     * 进出小窗：进入时退出沉浸全屏，回全屏时重新进入沉浸全屏（指针低调外观随之恢复）。
     * 只在状态变化时动作；进出小窗不算方向下发时机，也不重建画面视口。
     */
    fun setPictureInPicture(inPictureInPicture: Boolean) {
        if (this.inPictureInPicture == inPictureInPicture) return
        this.inPictureInPicture = inPictureInPicture
        if (inPictureInPicture) {
            platform.setImmersive(false)
        } else if (latestFacts?.playerVisible == true) {
            platform.setImmersive(true)
        }
    }

    /** 回到前台：补做退后台期间因加载中没丢成的字节源丢弃。 */
    fun onReturnedToForeground() {
        staleSourceDiscard.onReturnedToForeground(platform::discardStaleSources)
    }

    /** 退到后台：后台播放关闭或已暂停时丢字节源；加载中只记待丢弃。 */
    fun onLeftForeground(backgroundPlaybackOff: Boolean, state: PlaybackState) {
        if (
            staleSourceDiscard.onLeftForeground(
                backgroundPlaybackOff = backgroundPlaybackOff,
                paused = state == PlaybackState.Paused,
                loading = state == PlaybackState.Loading,
            )
        ) {
            platform.discardStaleSources()
        }
    }

    /** 点开条目：加载开始前方向按条目类型判断。 */
    fun onEntryChosen(entryIsVideo: Boolean) {
        entryHasNoVideo = !entryIsVideo
    }

    /** 加载即将开始：方向的视频轨事实以加载结果为准，不再用扩展名判断。 */
    fun onOpeningPrepared() {
        entryHasNoVideo = false
    }

    fun beginPlayback() {
        orientation.beginPlayback()
    }

    fun clearOrientationOverride() {
        orientation.clearOverride()
    }

    fun toggleRotation(current: ScreenOrientation) {
        orientation.toggle(current)
    }

    /** 离开播放页：恢复系统栏与方向，转屏覆盖清零，比例保留到下一次回到同一会话。 */
    fun restoreBrowserChrome() {
        platform.setImmersive(false)
        orientation.clearOverride()
        // 离开播放页结束小窗状态：方向照常交回系统，之后的小窗退出回调不再恢复沉浸。
        inPictureInPicture = false
        dispatchOrientation(mode = null, facts = latestFacts)
    }

    private fun dispatchOrientation(mode: OrientationMode?, facts: PlayerHostFacts?) {
        // 小窗播放期间不下发方向：进出小窗不算方向下发时机。
        if (inPictureInPicture) return
        val audioOnly = entryHasNoVideo || facts?.let { fact ->
            fact.currentMedia?.let { mediaKindOf(it.name) == MediaKind.Audio } == true ||
                !fact.targetHasVideo
        } == true
        // 方向按「该显示的那一帧」的比例判定：后台切集后新目标比例未到就是 null，
        // 按比例未知锁住当前方向，不拿上一集的旧比例先转屏。
        val videoAspectRatio = facts?.picturePlacement?.aspectRatio
        val target = screenOrientationMode(
            mode = mode,
            videoAspectRatio = videoAspectRatio,
            rotationOverride = orientation.override,
            audioOnly = audioOnly,
        )
        if (target == platform.requestedOrientation) return
        platform.log(
            "方向判定: 模式=$mode 比例=$videoAspectRatio 覆盖=${orientation.override} 无视频=$audioOnly " +
                "目标=$target 当前=${platform.requestedOrientation}",
        )
        platform.setRequestedOrientation(target)
    }

    private fun navigationLine(facts: PlayerHostFacts): String = when {
        facts.playerVisible -> "导航: 播放页"
        facts.navigation.screen == AppScreen.Sources ->
            "导航: ${facts.navigation.screen.name} ${facts.navigation.sourcesProtocol.name}"
        else -> "导航: ${facts.navigation.screen.name}"
    }
}

/** 播放页封面选择：目标与是否需要先清空上一张。 */
internal data class PlayerCoverTarget(val media: MediaFile, val clearPrevious: Boolean)

/**
 * 播放页封面只给播放页里可见的纯音频目标；同一目标进出播放页不清空，换目标才清空。
 */
internal fun playerCoverTarget(
    media: MediaFile?,
    playerVisible: Boolean,
    producedLocation: String?,
): PlayerCoverTarget? {
    val target = media?.takeIf { playerVisible && mediaKindOf(it.name) == MediaKind.Audio } ?: return null
    return PlayerCoverTarget(media = target, clearPrevious = target.location != producedLocation)
}
