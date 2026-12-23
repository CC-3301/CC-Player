package com.cc3301.ccplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.isActive
import kotlin.math.exp
import kotlin.math.roundToLong

/** 进度条显示向报告值靠近的时间常数：约 3 个时间常数（200ms）走完落定回跳。 */
internal const val SEEK_POSITION_RESPONSE_MILLIS = 60.0

/**
 * 位置报告停止后进度条最多外推的时长。
 * 报告正常时每 16～42ms 来一次；报告停了说明播放停顿（缓冲、读盘慢），
 * 进度条不能按墙钟一直超前，否则恢复播放时位置会大幅滚回去。
 */
internal const val SEEK_POSITION_MAX_EXTRAPOLATION_MILLIS = 200.0

/**
 * 进度条显示值的运动：播放中按经过时间逐帧外推，新报告到来时平滑靠近，不直接把显示值改成报告值。
 *
 * 只负责显示；播放位置、seek 与保存进度都不经过这里。
 * 拖动、预览与松手保持时由调用方直接显示覆盖值。
 */
internal class SeekPositionMotion(
    private val responseMillis: Double = SEEK_POSITION_RESPONSE_MILLIS,
) {
    private var shownMillis = Double.NaN
    private var reportedMillis = 0L
    private var reportedAtNanos = 0L
    private var lastFrameNanos = 0L
    private var wasPlaying = false

    /** 每帧调用一次，返回这一帧应显示的毫秒值。 */
    fun frame(
        frameTimeNanos: Long,
        positionMillis: Long,
        durationMillis: Long,
        playing: Boolean,
        overlayMillis: Long?,
    ): Long {
        val duration = durationMillis.coerceAtLeast(0L)
        val upper = duration.toDouble()
        val reported = positionMillis.coerceIn(0L, duration)
        if (shownMillis.isNaN()) {
            shownMillis = (overlayMillis ?: reported).coerceIn(0L, duration).toDouble()
            reportedMillis = reported
            reportedAtNanos = frameTimeNanos
            lastFrameNanos = frameTimeNanos
            wasPlaying = playing
            return shownMillis.roundToLong()
        }
        if (overlayMillis != null) {
            shownMillis = overlayMillis.coerceIn(0L, duration).toDouble()
            reportedMillis = reported
            reportedAtNanos = frameTimeNanos
            lastFrameNanos = frameTimeNanos
            wasPlaying = playing
            return shownMillis.roundToLong()
        }
        if (duration == 0L) {
            shownMillis = reported.toDouble()
            reportedMillis = reported
            reportedAtNanos = frameTimeNanos
            lastFrameNanos = frameTimeNanos
            wasPlaying = playing
            return reported
        }
        // 新报告或播放/暂停切换都从这一刻重新起算外推时间，暂停期间不累计。
        if (reported != reportedMillis || playing != wasPlaying) {
            reportedMillis = reported
            reportedAtNanos = frameTimeNanos
            wasPlaying = playing
        }
        val elapsedMillis = if (playing) {
            ((frameTimeNanos - reportedAtNanos) / 1_000_000.0).coerceAtMost(SEEK_POSITION_MAX_EXTRAPOLATION_MILLIS)
        } else {
            0.0
        }
        val goal = (reportedMillis + elapsedMillis).coerceIn(0.0, upper)
        val deltaMillis = ((frameTimeNanos - lastFrameNanos) / 1_000_000.0).coerceAtLeast(0.0)
        if (deltaMillis > 0.0) {
            shownMillis += (goal - shownMillis) * (1.0 - exp(-deltaMillis / responseMillis))
        }
        lastFrameNanos = frameTimeNanos
        shownMillis = shownMillis.coerceIn(0.0, upper)
        return shownMillis.roundToLong()
    }
}

/** 进度条这一帧的显示位置；覆盖值有效时直接返回覆盖值（跟手，不套平滑）。 */
@Composable
internal fun rememberSeekBarDisplayPosition(
    mediaKey: String,
    positionMillis: Long,
    durationMillis: Long,
    playing: Boolean,
    overlayMillis: Long?,
): Long {
    val motion = remember(mediaKey) { SeekPositionMotion() }
    val latestPosition = rememberUpdatedState(positionMillis)
    val latestDuration = rememberUpdatedState(durationMillis)
    val latestPlaying = rememberUpdatedState(playing)
    val latestOverlay = rememberUpdatedState(overlayMillis)
    var displayed by remember(mediaKey) { mutableLongStateOf(positionMillis) }
    LaunchedEffect(mediaKey) {
        while (isActive) {
            withFrameNanos { frameTimeNanos ->
                val next = motion.frame(
                    frameTimeNanos = frameTimeNanos,
                    positionMillis = latestPosition.value,
                    durationMillis = latestDuration.value,
                    playing = latestPlaying.value,
                    overlayMillis = latestOverlay.value,
                )
                if (next != displayed) displayed = next
            }
        }
    }
    return overlayMillis ?: displayed
}
