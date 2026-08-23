package com.example.iptv.ui

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.platform.testTag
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
import com.example.iptv.player.CatchupTimeline
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun CatchupScreen(
    channels: List<Channel>,
    startChannelId: String,
    repository: CatchupRepository,
    onBackToLive: () -> Unit,
    engineFactory: CatchupPlaybackEngineFactory? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyFocus = remember { FocusRequester() }
    val videoFocus = remember { FocusRequester() }
    val dateFocus = remember { FocusRequester() }
    val controller = remember(channels, startChannelId, repository, engineFactory) {
        CatchupPlayerController(
            channels = channels,
            startChannelId = startChannelId,
            repository = repository,
            engineFactory = engineFactory ?: CatchupPlaybackEngineFactory { Media3CatchupPlaybackEngine(context) },
            scope = scope,
        )
    }
    val state by controller.state.collectAsStateWithLifecycle()
    val activePlayer by controller.activePlayer.collectAsStateWithLifecycle()
    val displayTime by controller.displayTime.collectAsStateWithLifecycle()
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
    LaunchedEffect(controller, state.status) {
        while (isActive && state.status == CatchupPlaybackStatus.PLAYING) {
            controller.refreshPlaybackClock()
            delay(CATCHUP_CLOCK_TICK_MILLIS)
        }
    }
    LaunchedEffect(controller, state.status) {
        if (state.status == CatchupPlaybackStatus.LATEST) {
            delay(LATEST_RETURN_MILLIS)
            controller.release()
            onBackToLive()
        }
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
                    KeyEvent.KEYCODE_DPAD_UP -> if (controlsHaveFocus) return@onPreviewKeyEvent false else controller.channelUp()
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (controlsHaveFocus) return@onPreviewKeyEvent false else controller.channelDown()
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(videoFocus)
                .focusable()
                .clickable { videoFocus.requestFocus() }
                .testTag("catchup-video-surface"),
        )
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth(0.72f)
                .widthIn(max = 720.dp)
                .background(Color(0xCC101418))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "回看 · ${state.channel.number}  ${state.channel.name}",
                color = Color.White,
                fontSize = 24.sp,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("catchup-channel-title"),
            )
            Text(
                displayTime?.let(::formatCatchupLocalTime) ?: state.playbackTime?.let(::formatCatchupLocalTime) ?: "正在加载录像",
                color = Color(0xFFD5DBDF),
                fontSize = 18.sp,
                maxLines = 1,
                modifier = Modifier.fillMaxWidth().testTag("catchup-playback-time"),
            )
        }
        CatchupControls(
            state = state.status,
            error = state.errorMessage,
            availableMinutes = availableMinutes,
            selected = displayTime ?: state.playbackTime,
            nextAvailableStart = state.nextAvailableStart,
            onSelectTime = controller::selectTime,
            onSeek = controller::seekBySeconds,
            onToggle = controller::togglePlayPause,
            onRetry = controller::retry,
            onJumpToNext = { controller.selectTime(it) },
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
    nextAvailableStart: Instant?,
    onSelectTime: (Instant) -> Unit,
    onSeek: (Long) -> Unit,
    onToggle: () -> Unit,
    onRetry: () -> Unit,
    onJumpToNext: (Instant) -> Unit,
    modifier: Modifier = Modifier,
    dateFocus: FocusRequester,
) {
    val hourFocus = remember { FocusRequester() }
    val minuteFocus = remember { FocusRequester() }
    val navigateSelector: (CatchupSelector) -> Unit = { target ->
        when (target) {
            CatchupSelector.DATE -> dateFocus.requestFocus()
            CatchupSelector.HOUR -> hourFocus.requestFocus()
            CatchupSelector.MINUTE -> minuteFocus.requestFocus()
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xD9101418))
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .testTag("catchup-controls"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CatchupControlButton("后退 30 秒") { onSeek(-30) }
            CatchupControlButton(if (state == CatchupPlaybackStatus.PAUSED) "播放" else "暂停", onToggle)
            CatchupControlButton("快进 30 秒") { onSeek(30) }
        }
        if (availableMinutes.isNotEmpty()) {
            val reference = selected ?: availableMinutes.last()
            val selectedDate = selected?.atZone(CATCHUP_ZONE)?.toLocalDate()
            val dateValues = availableMinutes.distinctBy { it.atZone(CATCHUP_ZONE).toLocalDate() }
            val hourValues = availableMinutes.filter { it.atZone(CATCHUP_ZONE).toLocalDate() == selectedDate }
                .distinctBy { it.atZone(CATCHUP_ZONE).hour }
            val selectedHour = hourValues.firstOrNull { it.atZone(CATCHUP_ZONE).hour == selected?.atZone(CATCHUP_ZONE)?.hour }
                ?: hourValues.firstOrNull()
            Text("日期", color = Color(0xFFD5DBDF), fontSize = 15.sp)
            CatchupPickerRow(
                values = dateValues,
                selected = selected,
                label = { catchupDateLabel(it, reference) },
                onSelect = onSelectTime,
                initialFocus = dateFocus,
                selector = CatchupSelector.DATE,
                onVerticalNavigation = navigateSelector,
            )
            Text("小时", color = Color(0xFFD5DBDF), fontSize = 15.sp)
            CatchupPickerRow(
                values = hourValues,
                selected = selected,
                label = { "%02d 时".format(it.atZone(CATCHUP_ZONE).hour) },
                onSelect = onSelectTime,
                initialFocus = hourFocus,
                selector = CatchupSelector.HOUR,
                onVerticalNavigation = navigateSelector,
            )
            Text("分钟", color = Color(0xFFD5DBDF), fontSize = 15.sp)
            CatchupMinuteRow(
                options = selectedHour?.let { catchupMinuteOptions(it, availableMinutes.toSet()) }.orEmpty(),
                selected = selected,
                onSelect = onSelectTime,
                initialFocus = minuteFocus,
                onVerticalNavigation = navigateSelector,
            )
        }
        when (state) {
            CatchupPlaybackStatus.GAP -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("所选位置存在录像空档", color = Color(0xFFFFD166), fontSize = 16.sp)
                nextAvailableStart?.let {
                    CatchupControlButton("跳到下一可用时间") { onJumpToNext(it) }
                }
            }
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
private fun CatchupMinuteRow(
    options: List<CatchupMinuteOption>,
    selected: Instant?,
    onSelect: (Instant) -> Unit,
    initialFocus: FocusRequester,
    onVerticalNavigation: (CatchupSelector) -> Unit,
) {
    val initialFocusIndex = initialCatchupMinuteFocus(options.map { it.time }, options.filter { it.enabled }.map { it.time }.toSet())
    val focusRequesters = remember(options, initialFocus) {
        List(options.size) { index -> if (index == initialFocusIndex) initialFocus else FocusRequester() }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        itemsIndexed(options, key = { _, option -> option.time.toEpochMilli() }) { index, option ->
            Button(
                onClick = { onSelect(option.time) },
                enabled = option.enabled,
                modifier = Modifier
                    .focusRequester(focusRequesters[index])
                    .onPreviewKeyEvent { event ->
                        when {
                            event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN -> false
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP -> {
                                onVerticalNavigation(nextCatchupSelector(CatchupSelector.MINUTE, -1))
                                true
                            }
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> true
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                                event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                val target = nextEnabledCatchupMinute(
                                    index,
                                    if (event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1,
                                    options.map { it.time },
                                    options.filter { it.enabled }.map { it.time }.toSet(),
                                )
                                if (target != index) focusRequesters[target].requestFocus()
                                true
                            }
                            else -> false
                        }
                    }
                    .widthIn(min = 72.dp, max = 88.dp)
                    .heightIn(min = 48.dp)
                    .tvFocusBorder(
                        if (selected?.truncatedTo(java.time.temporal.ChronoUnit.MINUTES) == option.time) Color.White else TvFocusColor,
                    ),
            ) {
                Text(
                    "%02d 分".format(option.time.atZone(CATCHUP_ZONE).minute),
                    color = if (option.enabled) Color.White else Color(0xFF7B858C),
                    maxLines = 1,
                )
            }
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
    selector: CatchupSelector,
    onVerticalNavigation: (CatchupSelector) -> Unit,
) {
    val focusRequesters = remember(values, initialFocus, initialFocusIndex) {
        List(values.size) { index -> if (index == initialFocusIndex && initialFocus != null) initialFocus else FocusRequester() }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        itemsIndexed(values, key = { _, value -> value.toEpochMilli() }) { index, value ->
            Button(
                onClick = { onSelect(value) },
                modifier = Modifier
                    .focusRequester(focusRequesters[index])
                    .onPreviewKeyEvent { event ->
                        when {
                            event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN -> false
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP -> {
                                onVerticalNavigation(nextCatchupSelector(selector, -1))
                                true
                            }
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                                onVerticalNavigation(nextCatchupSelector(selector, 1))
                                true
                            }
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                                event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                val direction = if (event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                                focusRequesters[(index + direction + values.size) % values.size].requestFocus()
                                true
                            }
                            else -> false
                        }
                    }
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

internal fun initialLiveActionFocus(): Int = 0

internal fun nextLiveActionFocus(current: Int, direction: Int, size: Int): Int {
    if (size <= 0) return -1
    return (current.coerceIn(0, size - 1) + if (direction < 0) size - 1 else 1) % size
}

internal fun releaseLiveThenOpenCatchup(releaseLive: () -> Unit, openCatchup: () -> Unit) {
    releaseLive()
    openCatchup()
}

internal fun catchupMinuteEnabled(minute: Instant, enabled: Set<Instant>): Boolean = minute in enabled

internal data class CatchupMinuteOption(val time: Instant, val enabled: Boolean)

internal fun catchupDateLabel(time: Instant, reference: Instant): String = CatchupTimeline.dayLabel(time, reference)

internal fun catchupMinuteOptions(selectedHour: Instant, enabled: Set<Instant>): List<CatchupMinuteOption> {
    val hour = selectedHour.atZone(CATCHUP_ZONE).withMinute(0).withSecond(0).withNano(0)
    return (0..59).map { minute ->
        val time = hour.plusMinutes(minute.toLong()).toInstant()
        CatchupMinuteOption(time, time in enabled)
    }
}

internal fun initialCatchupMinuteFocus(minutes: List<Instant>, enabled: Set<Instant>): Int =
    minutes.indexOfFirst { it in enabled }

internal enum class CatchupSelector { DATE, HOUR, MINUTE }

internal fun nextCatchupSelector(current: CatchupSelector, direction: Int): CatchupSelector = when (current) {
    CatchupSelector.DATE -> if (direction > 0) CatchupSelector.HOUR else CatchupSelector.DATE
    CatchupSelector.HOUR -> if (direction > 0) CatchupSelector.MINUTE else CatchupSelector.DATE
    CatchupSelector.MINUTE -> if (direction < 0) CatchupSelector.HOUR else CatchupSelector.MINUTE
}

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
private const val CATCHUP_CLOCK_TICK_MILLIS = 1_000L
private const val LATEST_RETURN_MILLIS = 2_000L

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
