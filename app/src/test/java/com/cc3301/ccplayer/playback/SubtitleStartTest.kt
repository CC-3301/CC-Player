package com.cc3301.ccplayer.playback

import com.cc3301.ccplayer.library.MediaFile
import com.cc3301.ccplayer.library.testDocument
import org.junit.Assert.assertEquals
import org.junit.Test

/** 表驱动：起播时加载哪几路外挂、显示哪一路字幕。 */
class SubtitleStartTest {

    private val firstEmbedded = SubtitleTrack(id = 3, language = "chs", title = "简体", isDefault = false)
    private val secondEmbedded = SubtitleTrack(id = 5, language = "eng", title = null, isDefault = false)

    @Test
    fun `有内嵌没有外挂：显示内嵌，没有要加载的外挂`() {
        val decision = subtitleStartDecision("ep01.mkv", listOf(firstEmbedded), entries("封面.jpg"))

        assertEquals(emptyList<MediaFile>(), decision.externalToLoad)
        assertEquals(SubtitleSelection.Embedded(3), decision.selection)
    }

    @Test
    fun `内嵌轨道都没有 default 标记时取第一条`() {
        val decision = subtitleStartDecision("ep01.mkv", listOf(firstEmbedded, secondEmbedded), emptyList())

        assertEquals(SubtitleSelection.Embedded(3), decision.selection)
    }

    private fun entries(vararg names: String): List<MediaFile> = names.map { testDocument(it, "root/$it") }
}
