package com.cc3301.ccplayer.ui

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.MediaKind
import com.cc3301.ccplayer.library.mediaKindOf
import com.cc3301.ccplayer.playback.PicturePlacement
import com.cc3301.ccplayer.playback.PlaybackController
import com.cc3301.ccplayer.playback.PlaybackProgress
import com.cc3301.ccplayer.playback.PlaybackState
import com.cc3301.ccplayer.playback.SeekSettlement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * 播放页从播放控制层取到的事实快照。
 *
 * 只放控制层状态；打开交接的入口阶段与宿主给的方向、连播在组装会话事实时另传。
 */
internal data class PlayerScreenFacts(
    val playbackState: PlaybackState = PlaybackState.Idle,
    val playPauseIntentPaused: Boolean = false,
    val progress: PlaybackProgress = PlaybackProgress(),
    val seekPreviewMillis: Long? = null,
    val seekSettlement: SeekSettlement? = null,
    val currentIndex: Int = -1,
    val switching: Boolean = false,
    val restoring: Boolean = false,
    val buffering: Boolean = false,
    val playbackFailed: Boolean = false,
    val picturePlacement: PicturePlacement = PicturePlacement(),
    val quietBlack: Boolean = false,
    val targetHasVideo: Boolean = true,
    val frameDiscards: Long = 0L,
    val viewportGeometrySets: Long = 0L,
    val menu: PlayerMenuFacts = PlayerMenuFacts(),
    val content: PlayerScreenContent = PlayerScreenContent(),
) {
    /** 当前目标条目；没有条目时为 null。 */
    val currentMedia: MediaFile? get() = content.playlist.getOrNull(currentIndex)

    /** 当前目标是否纯音频：只有这类目标使用封面层。 */
    val audioTarget: Boolean
        get() = currentMedia?.let { mediaKindOf(it.name) == MediaKind.Audio } == true
}

/** 加载事实：入口阶段来自打开交接，其余取自本快照；调用方可以覆盖控制层状态。 */
internal fun PlayerScreenFacts.loading(
    entryPhase: EntryPhase?,
    preparesInPage: Boolean,
    playbackState: PlaybackState = this.playbackState,
    switching: Boolean = this.switching,
    restoring: Boolean = this.restoring,
): PlayerLoadingFacts = playerScreenLoading(
    PlayerScreenLoadFacts(
        entryPhase = entryPhase,
        preparesInPage = preparesInPage,
        playbackState = playbackState,
        switching = switching,
        restoring = restoring,
        controllerBuffering = buffering,
    ),
)

/** 播放页会话事实：进度与画面、加载阶段、菜单偏好三组一起从本快照组装。 */
internal fun PlayerScreenFacts.session(
    entryPhase: EntryPhase?,
    preparesInPage: Boolean,
    host: PlayerHostMenuFacts,
): PlayerScreenState = PlayerScreenState(
    progress = PlayerProgressFacts(
        playPauseIntentPaused = playPauseIntentPaused,
        playing = playbackState == PlaybackState.Playing,
        progress = progress,
        seekPreviewMillis = seekPreviewMillis,
        seekSettlement = seekSettlement,
        currentIndex = currentIndex,
        picturePlacement = picturePlacement,
        quietBlack = quietBlack,
        audioTarget = audioTarget,
        playbackFailed = playbackFailed,
    ),
    loading = loading(entryPhase, preparesInPage),
    menu = menu.copy(host = host),
)

/** 播放页内容：列表、字幕与封面；封面由调用方按目标缓存给出。 */
internal fun PlayerScreenFacts.withCover(coverFile: File?): PlayerScreenContent =
    content.copy(coverFile = coverFile)

/**
 * 播放页事实装配：把播放控制层的状态流收成 [PlayerScreenFacts] 快照。
 *
 * 控制层的每个状态流只在这里接一次；快照初值直接取控制层当前值，因此挂上后即可读到事实。
 * 新增一个控制层事实只改 [PlayerScreenFacts] 与本类的读取、收集各一处。
 */
internal class PlayerScreenFactsAssembly(private val controller: PlaybackController) {

    private val _facts = MutableStateFlow(snapshot(controller))

    /** 装配好的稳定事实来源。 */
    val facts: StateFlow<PlayerScreenFacts> = _facts.asStateFlow()

    /** 开始收集控制层状态；取消返回的 Job 即停止收集。 */
    fun start(scope: CoroutineScope): Job = scope.launch {
        track(controller.state) { facts, value -> facts.copy(playbackState = value) }
        track(controller.playPauseIntentPaused) { facts, value -> facts.copy(playPauseIntentPaused = value) }
        track(controller.progress) { facts, value -> facts.copy(progress = value) }
        track(controller.seekPreviewMillis) { facts, value -> facts.copy(seekPreviewMillis = value) }
        track(controller.seekSettlement) { facts, value -> facts.copy(seekSettlement = value) }
        track(controller.currentIndex) { facts, value -> facts.copy(currentIndex = value) }
        track(controller.playlist) { facts, value ->
            facts.copy(content = facts.content.copy(playlist = value))
        }
        track(controller.decodeMode) { facts, value ->
            facts.copy(menu = facts.menu.copy(decodeMode = value))
        }
        track(controller.loopMode) { facts, value ->
            facts.copy(menu = facts.menu.copy(loopMode = value))
        }
        track(controller.sleepTimerState) { facts, value ->
            facts.copy(menu = facts.menu.copy(sleepTimerState = value))
        }
        track(controller.sleepTimerOption) { facts, value ->
            facts.copy(menu = facts.menu.copy(sleepTimerOption = value))
        }
        track(controller.subtitleSelection) { facts, value ->
            facts.copy(menu = facts.menu.copy(subtitleSelection = value))
        }
        track(controller.switching) { facts, value -> facts.copy(switching = value) }
        track(controller.restoring) { facts, value -> facts.copy(restoring = value) }
        track(controller.buffering) { facts, value -> facts.copy(buffering = value) }
        track(controller.playbackFailed) { facts, value -> facts.copy(playbackFailed = value) }
        track(controller.picturePlacement) { facts, value -> facts.copy(picturePlacement = value) }
        track(controller.quietBlack) { facts, value -> facts.copy(quietBlack = value) }
        track(controller.targetHasVideo) { facts, value -> facts.copy(targetHasVideo = value) }
        track(controller.frameDiscards) { facts, value -> facts.copy(frameDiscards = value) }
        track(controller.viewportGeometrySets) { facts, value -> facts.copy(viewportGeometrySets = value) }
        track(controller.subtitleTracks) { facts, value ->
            facts.copy(content = facts.content.copy(subtitleTracks = value))
        }
        track(controller.externalSubtitles) { facts, value ->
            facts.copy(content = facts.content.copy(externalSubtitles = value))
        }
    }

    private fun <T> CoroutineScope.track(
        flow: Flow<T>,
        apply: (PlayerScreenFacts, T) -> PlayerScreenFacts,
    ) {
        launch {
            flow.collect { value ->
                _facts.update { current -> apply(current, value) }
            }
        }
    }

    private companion object {
        /** 快照初值：直接取控制层当前值，挂上后同步可读。 */
        fun snapshot(controller: PlaybackController): PlayerScreenFacts = PlayerScreenFacts(
            playbackState = controller.state.value,
            playPauseIntentPaused = controller.playPauseIntentPaused.value,
            progress = controller.progress.value,
            seekPreviewMillis = controller.seekPreviewMillis.value,
            seekSettlement = controller.seekSettlement.value,
            currentIndex = controller.currentIndex.value,
            switching = controller.switching.value,
            restoring = controller.restoring.value,
            buffering = controller.buffering.value,
            playbackFailed = controller.playbackFailed.value,
            picturePlacement = controller.picturePlacement.value,
            quietBlack = controller.quietBlack.value,
            targetHasVideo = controller.targetHasVideo.value,
            frameDiscards = controller.frameDiscards.value,
            viewportGeometrySets = controller.viewportGeometrySets.value,
            menu = PlayerMenuFacts(
                decodeMode = controller.decodeMode.value,
                loopMode = controller.loopMode.value,
                sleepTimerState = controller.sleepTimerState.value,
                sleepTimerOption = controller.sleepTimerOption.value,
                subtitleSelection = controller.subtitleSelection.value,
            ),
            content = PlayerScreenContent(
                playlist = controller.playlist.value,
                subtitleTracks = controller.subtitleTracks.value,
                externalSubtitles = controller.externalSubtitles.value,
            ),
        )
    }
}
