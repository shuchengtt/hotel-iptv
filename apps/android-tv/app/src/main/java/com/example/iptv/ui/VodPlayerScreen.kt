package com.example.iptv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.example.iptv.data.VodResumeStorage
import com.example.iptv.domain.VodTitle
import com.example.iptv.player.Media3VodPlaybackEngine
import com.example.iptv.player.VodPlayerController
import kotlinx.coroutines.delay

@Composable
fun VodPlayerScreen(
    title: VodTitle,
    episodeId: String,
    resumeStore: VodResumeStorage,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(title.id, episodeId) {
        VodPlayerController(title.episodes, episodeId, Media3VodPlaybackEngine(context), resumeStore, scope)
    }
    val state by controller.state.collectAsStateWithLifecycle()
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(state.episode.durationMs) }
    var episodePanel by remember { mutableStateOf(false) }

    LaunchedEffect(controller) {
        while (true) {
            position = controller.position
            duration = controller.duration.takeIf { it > 0 } ?: state.episode.durationMs
            delay(500L)
        }
    }
    DisposableEffect(controller) { onDispose(controller::release) }
    BackHandler {
        if (episodePanel) episodePanel = false else onBack()
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; player = controller.player } },
            update = { it.player = controller.player },
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Color(0xB8000000)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("${title.title} · ${state.episode.name}", color = Color.White, fontSize = 22.sp)
            Text("${formatVodTime(position)} / ${formatVodTime(duration)}", color = Color(0xFFD5DBDF), fontSize = 16.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { controller.previousEpisode() }, modifier = Modifier.tvFocusBorder()) { Text("上一集") }
                Button(onClick = { controller.seekBy(-10_000L) }, modifier = Modifier.tvFocusBorder()) { Text("后退 10 秒") }
                Button(onClick = controller::togglePlayPause, modifier = Modifier.tvFocusBorder()) { Text(if (controller.playing) "暂停" else "播放") }
                Button(onClick = { controller.seekBy(10_000L) }, modifier = Modifier.tvFocusBorder()) { Text("快进 10 秒") }
                Button(onClick = { controller.nextEpisode() }, modifier = Modifier.tvFocusBorder()) { Text("下一集") }
                Button(onClick = { episodePanel = !episodePanel }, modifier = Modifier.tvFocusBorder()) { Text("选集") }
            }
            if (state.error != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.error.orEmpty(), color = Color(0xFFFFB4B4), fontSize = 16.sp)
                    Button(onClick = controller::retry, modifier = Modifier.tvFocusBorder()) { Text("重试") }
                }
            }
            if (episodePanel) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sortedVodEpisodes(title).forEach { episode ->
                        Button(onClick = { controller.selectEpisode(episode.id); episodePanel = false }, modifier = Modifier.tvFocusBorder()) {
                            Text(episode.episodeNumber.toString())
                        }
                    }
                }
            }
        }
    }
}

private fun formatVodTime(value: Long): String {
    val seconds = (value.coerceAtLeast(0L) / 1_000L)
    return "%02d:%02d".format(seconds / 60, seconds % 60)
}
