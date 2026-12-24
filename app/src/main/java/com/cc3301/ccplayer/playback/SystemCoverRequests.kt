package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.systemMonotonicMillis
import kotlinx.coroutines.Job

/**
 * 系统媒体封面生成的受理：当前生成任务与补发计数放在进程级，播放服务重建后仍然有效。
 * 补发次数与间隔见 `docs/spec/player.md` 的「通知栏媒体控制」。
 */
internal class SystemCoverRequests(
    private val start: (suspend () -> Unit) -> Job,
    private val now: () -> Long = ::systemMonotonicMillis,
) {
    private var job: Job? = null
    private var media: MediaFile? = null
    private var retries = 0
    private var lastAttemptAt = 0L

    /** 换媒体开始生成：换到别的媒体时取消上一次生成、补发次数从零计；同一媒体重新进入不打断在跑的生成。 */
    fun switchTo(media: MediaFile, generate: suspend () -> Unit) {
        if (media == this.media) {
            if (job?.isActive == true) return
        } else {
            this.media = media
            retries = 0
            lastAttemptAt = now()
        }
        job?.cancel()
        job = start(generate)
    }

    /** 通知刷新取用一次补发额度并生成；不是当前媒体、生成在跑、额度用尽或间隔不足时不取。 */
    fun claimRetry(media: MediaFile, generate: suspend () -> Unit) {
        if (media != this.media) return
        if (job?.isActive == true) return
        if (retries >= MAX_RETRIES) return
        val current = now()
        if (current - lastAttemptAt < RETRY_INTERVAL_MILLIS) return
        retries += 1
        lastAttemptAt = current
        job = start(generate)
    }

    private companion object {
        const val MAX_RETRIES = 3
        const val RETRY_INTERVAL_MILLIS = 2_000L
    }
}
