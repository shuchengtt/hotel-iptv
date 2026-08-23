package com.example.iptv.ui

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.example.iptv.data.CatchupRepository
import com.example.iptv.domain.Channel
import com.example.iptv.player.CatchupPlaybackStatus
import com.example.iptv.player.CatchupPlayerController
import com.example.iptv.player.CatchupPlaybackEngineFactory
import com.example.iptv.player.Media3CatchupPlaybackEngine
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun CatchupScreen(
    channels: List<Channel>,
    startChannelId: String,
    repository: CatchupRepository,
    onBackToLive: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyFocus = remember { FocusRequester() }
    val dateFocus = remember { FocusRequester() }
    val controller = remember(channels, startChannelId, repository) {
        CatchupPlayerController(
            channels = channels,
            startChannelId = startChannelId,
            repository = repository,
            engineFactory = CatchupPlaybackEngineFactory { Media3CatchupPlaybackEngine(context) },
            scope = scope,
        )
    }
    val state by controller.state.collectAsStateWithLifecycle()
    val activePlayer by controller.activePlayer.collectAsStateWithLifecycle()
    var playerView: PlayerView? by remember { mutableStateOf(null) }
    var controlsHaveFocus by remember { mutableStateOf(false) }
    val availableMinutes = remember(state.availability) { catchupSelectableMinutes(state.availability?.ranges.orEmpty()) }

    DisposableEffect(controller) {
        onDispose {
            playerView?.player = null
            controller.release()
        }
    }
    LaunchedEffect(Unit) { keyFocus.requestFocus() }
    LaunchedEffect(availableMinutes) {
        if (availableMinutes.isNotEmpty()) dateFocus.requestFocus()
    }
    BackHandler {
        controller.release()
        onBackToLive()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(keyFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (controlsHaveFocus) return@onPreviewKeyEvent false else controller.seekBySeconds(-30)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (controlsHaveFocus) return@onPreviewKeyEvent false else controller.seekBySeconds(30)
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (controlsHaveFocus) return@onPreviewKeyEvent false else controller.togglePlayPause()
                    KeyEvent.KEYCODE_BACK -> {
                        controller.release()
                        onBackToLive()
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            },
    ) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = false
                    keepScreenOn = true
                    player = activePlayer
                    playerView = this
                }
            },
            update = { it.player = activePlayer },
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier.align(Alignment.TopStart).background(Color(0xCC101418)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("回看 · ${state.channel.number}  ${state.channel.name}", color = Color.White, fontSize = 24.sp)
            Text(
                state.playbackTime?.let(::formatCatchupLocalTime) ?: "正在加载录像",
                color = Color(0xFFD5DBDF),
                fontSize = 18.sp,
            )
        }
        CatchupControls(
            state = state.status,
            error = state.errorMessage,
            availableMinutes = availableMinutes,
            selected = state.playbackTime,
            onSelectTime = controller::selectTime,
            onSeek = controller::seekBySeconds,
            onToggle = controller::togglePlayPause,
            onRetry = controller::retry,
            modifier = Modifier.align(Alignment.BottomCenter).onFocusChanged { controlsHaveFocus = it.hasFocus },
            dateFocus = dateFocus,
        )
    }
}

@Composable
private fun CatchupControls(
    state: CatchupPlaybackStatus,
    error: String?,
    availableMinutes: List<Instant>,
    selected: Instant?,
    onSelectTime: (Instant) -> Unit,
    onSeek: (Long) -> Unit,
    onToggle: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    dateFocus: FocusRequester,
) {
    Column(
        modifier = modifier.fillMaxWidth().background(Color(0xD9101418)).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CatchupControlButton("后退 30 秒") { onSeek(-30) }
            CatchupControlButton(if (state == CatchupPlaybackStatus.PAUSED) "播放" else "暂停", onToggle)
            CatchupControlButton("快进 30 秒") { onSeek(30) }
        }
        if (availableMinutes.isNotEmpty()) {
            Text("日期", color = Color(0xFFD5DBDF), fontSize = 15.sp)
            CatchupPickerRow(
                values = availableMinutes.distinctBy { it.atZone(CATCHUP_ZONE).toLocalDate() },
                selected = selected,
                label = { it.atZone(CATCHUP_ZONE).toLocalDate().toString() },
                onSelect = onSelectTime,
                initialFocus = dateFocus,
            )
            Text("小时", color = Color(0xFFD5DBDF), fontSize = 15.sp)
            CatchupPickerRow(
                values = availableMinutes.distinctBy { it.atZone(CATCHUP_ZONE).hour },
                selected = selected,
                label = { "%02d 时".format(it.atZone(CATCHUP_ZONE).hour) },
                onSelect = onSelectTime,
            )
            Text("分钟", color = Color(0xFFD5DBDF), fontSize = 15.sp)
            CatchupPickerRow(
                values = availableMinutes,
                selected = selected,
                label = { "%02d 分".format(it.atZone(CATCHUP_ZONE).minute) },
                onSelect = onSelectTime,
                initialFocusIndex = initialCatchupMinuteFocus(availableMinutes, availableMinutes.toSet()),
            )
        }
        when (state) {
            CatchupPlaybackStatus.GAP -> Text("所选位置存在录像空档", color = Color(0xFFFFD166), fontSize = 16.sp)
            CatchupPlaybackStatus.LATEST -> Text("已到达最新可回看位置", color = Color(0xFFFFD166), fontSize = 16.sp)
            CatchupPlaybackStatus.EMPTY -> Text("暂无可回看录像", color = Color(0xFFFFD166), fontSize = 16.sp)
            CatchupPlaybackStatus.ERROR -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(error ?: "回看服务异常", color = Color(0xFFFFB4AB), fontSize = 16.sp)
                CatchupControlButton("重试", onRetry)
            }
            else -> Unit
        }
    }
}

@Composable
private fun CatchupPickerRow(
    values: List<Instant>,
    selected: Instant?,
    label: (Instant) -> String,
    onSelect: (Instant) -> Unit,
    initialFocus: FocusRequester? = null,
    initialFocusIndex: Int = 0,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        items(values, key = { it.toEpochMilli() }) { value ->
            Button(
                onClick = { onSelect(value) },
                modifier = Modifier
                    .then(
                        if (initialFocus != null && values.indexOf(value) == initialFocusIndex) {
                            Modifier.focusRequester(initialFocus)
                        } else {
                            Modifier
                        },
                    )
                    .widthIn(min = 88.dp, max = 132.dp)
                    .heightIn(min = 48.dp)
                    .tvFocusBorder(if (selected == value) Color.White else TvFocusColor),
            ) { Text(label(value), maxLines = 1) }
        }
    }
}

@Composable
private fun CatchupControlButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.widthIn(min = 112.dp, max = 144.dp).heightIn(min = 56.dp).tvFocusBorder(),
    ) { Text(label, maxLines = 1) }
}

internal val liveActionLabels = listOf("频道列表", "回看", "返回首页")

internal fun releaseLiveThenOpenCatchup(releaseLive: () -> Unit, openCatchup: () -> Unit) {
    releaseLive()
    openCatchup()
}

internal fun catchupMinuteEnabled(minute: Instant, enabled: Set<Instant>): Boolean = minute in enabled

internal fun initialCatchupMinuteFocus(minutes: List<Instant>, enabled: Set<Instant>): Int =
    minutes.indexOfFirst { it in enabled }

internal fun nextEnabledCatchupMinute(
    currentIndex: Int,
    direction: Int,
    minutes: List<Instant>,
    enabled: Set<Instant>,
): Int {
    if (minutes.isEmpty()) return -1
    val step = if (direction < 0) -1 else 1
    var index = currentIndex.coerceIn(0, minutes.lastIndex)
    repeat(minutes.size) {
        index = (index + step + minutes.size) % minutes.size
        if (minutes[index] in enabled) return index
    }
    return currentIndex.coerceIn(0, minutes.lastIndex)
}

internal fun catchupControlLayoutFits(widthPx: Int, heightPx: Int): Boolean = widthPx >= 1_280 && heightPx >= 720

private val CATCHUP_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
private val CATCHUP_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

private fun catchupSelectableMinutes(ranges: List<com.example.iptv.data.CatchupRange>): List<Instant> = buildList {
    for (range in ranges) {
        var minute = range.start.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
        while (minute < range.end) {
            if (range.contains(minute)) add(minute)
            minute = minute.plusSeconds(60)
        }
    }
}

private fun formatCatchupLocalTime(time: Instant): String = CATCHUP_TIME_FORMAT.format(time.atZone(CATCHUP_ZONE))
