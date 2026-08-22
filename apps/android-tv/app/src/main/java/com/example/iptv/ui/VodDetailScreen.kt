package com.example.iptv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.example.iptv.data.TerminalCredentials
import com.example.iptv.data.VodResumeStorage
import com.example.iptv.domain.VodEpisode
import com.example.iptv.domain.VodTitle
import com.example.iptv.player.VodResumePolicy

fun sortedVodEpisodes(title: VodTitle): List<VodEpisode> =
    title.episodes.sortedWith(compareBy(VodEpisode::sortOrder, VodEpisode::episodeNumber))

fun vodPlaybackLabel(positionMs: Long, durationMs: Long): String =
    if (VodResumePolicy.startPosition(positionMs, durationMs) > 0) "继续播放" else "立即播放"

@Composable
fun VodDetailScreen(
    title: VodTitle?,
    credentials: TerminalCredentials?,
    resumeStore: VodResumeStorage,
    onPlay: (String) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    if (title == null) {
        StatusScreen("点播节目不存在")
        return
    }
    val episodes = sortedVodEpisodes(title)
    val first = episodes.first()
    val resume = resumeStore.positionFor(first.id) ?: 0L
    Row(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101418)).padding(56.dp),
        horizontalArrangement = Arrangement.spacedBy(42.dp),
    ) {
        VodCover(title.coverUrl, credentials, Modifier.width(280.dp).height(390.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(title.title, color = Color.White, fontSize = 38.sp)
            Text(title.introduction, color = Color(0xFFD5DBDF), fontSize = 21.sp, lineHeight = 32.sp, maxLines = 5)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Button(onClick = { onPlay(first.id) }, modifier = Modifier.tvFocusBorder()) {
                    Text(vodPlaybackLabel(resume, first.durationMs))
                }
                Button(onClick = onBack, modifier = Modifier.tvFocusBorder()) { Text("返回") }
            }
            Text("选集", color = Color.White, fontSize = 24.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(episodes, key = VodEpisode::id) { episode ->
                    Button(onClick = { onPlay(episode.id) }, modifier = Modifier.tvFocusBorder()) {
                        Text(if (episodes.size == 1) episode.name else episode.episodeNumber.toString())
                    }
                }
            }
        }
    }
}
