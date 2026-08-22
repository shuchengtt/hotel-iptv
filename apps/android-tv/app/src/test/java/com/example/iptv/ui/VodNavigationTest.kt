package com.example.iptv.ui

import com.example.iptv.domain.VodEpisode
import com.example.iptv.domain.VodTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VodNavigationTest {
    @Test
    fun `uses stable category order labels sorting and routes`() {
        assertEquals(listOf("电影", "电视剧", "综艺", "动漫", "短剧"), vodCategories.map { it.label })
        val titles = listOf(title("b", "movie", 2), title("a", "movie", 1))
        assertEquals(listOf("a", "b"), sortedVodTitles(titles, "movie").map { it.id })
        assertTrue(sortedVodTitles(titles, "animation").isEmpty())
        assertEquals("vod/a", Routes.vodDetail("a"))
        assertEquals("vod/a/episode-a/play", Routes.vodPlayer("a", "episode-a"))
        assertEquals("立即播放", vodPlaybackLabel(0L, 300_000L))
        assertEquals("继续播放", vodPlaybackLabel(60_000L, 300_000L))
    }
}

private fun title(id: String, category: String, sort: Int) = VodTitle(
    id, id, category, null, "简介", sort,
    listOf(VodEpisode("episode-$id", 1, "正片", "https://iptv.local/$id.mp4", 300_000, 1920, 1080, "h264", "aac", 1)),
)
