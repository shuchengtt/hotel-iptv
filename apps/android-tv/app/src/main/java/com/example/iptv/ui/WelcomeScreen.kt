package com.example.iptv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.iptv.data.TerminalCredentials
import com.example.iptv.data.WeatherState
import com.example.iptv.domain.PublishedConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Headers
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

fun nextCarouselIndex(current: Int, imageCount: Int): Int =
    if (imageCount > 1) (current + 1) % imageCount else 0

fun formatTemperature(value: Double): String = "${value.roundToInt()}\u2103"

fun formatHomeTime(value: LocalTime): String = value.format(DateTimeFormatter.ofPattern("HH:mm"))

fun formatHomeWeather(weatherState: WeatherState): String = when (weatherState) {
    is WeatherState.Ready -> "${weatherState.city} | ${weatherState.condition} ${formatTemperature(weatherState.temperatureC)}"
    WeatherState.Loading,
    WeatherState.Unavailable,
    -> "天气暂不可用"
}

fun homeDescriptionOrNull(description: String): String? = description.takeIf(String::isNotBlank)

fun homeAddressOrNull(address: String): String? = address.takeIf(String::isNotBlank)

fun authenticatedGalleryUrls(
    galleryUrls: List<String>,
    credentials: TerminalCredentials?,
): List<String> = if (credentials == null) emptyList() else galleryUrls.filter(String::isNotBlank)

@Composable
fun WelcomeScreen(
    config: PublishedConfig,
    credentials: TerminalCredentials?,
    weatherState: StateFlow<WeatherState> = MutableStateFlow(WeatherState.Loading),
    clock: () -> LocalTime = LocalTime::now,
    onLive: () -> Unit,
    onAnnouncements: () -> Unit,
) {
    val hotel = config.hotel
    val weather by weatherState.collectAsStateWithLifecycle()
    val localTime by produceState(initialValue = clock(), key1 = clock) {
        val now = clock()
        val elapsedMillis = now.second * 1_000L + now.nano / 1_000_000L
        delay(60_000L - elapsedMillis)
        while (true) {
            value = clock()
            delay(60_000L)
        }
    }
    val tileFocusRequesters = remember { List(4) { FocusRequester() } }
    var showDevelopmentDialog by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        tileFocusRequesters.first().requestFocus()
    }

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF101418))) {
        HomeBackgroundCarousel(hotel?.galleryUrls.orEmpty(), credentials)
        Box(modifier = Modifier.fillMaxSize().background(Color(0x59000000)))
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(0.56f).padding(end = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("WELCOME", color = Color.White, fontSize = 30.sp, maxLines = 1)
                    Text(" | ", color = TvFocusColor, fontSize = 25.sp, maxLines = 1)
                    Text(
                        text = hotel?.name ?: "酒店 IPTV",
                        color = Color.White,
                        fontSize = 22.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).testTag("home-hotel-name"),
                    )
                }
                Text(
                    text = "${formatHomeWeather(weather)} | ${formatHomeTime(localTime)}",
                    color = Color.White,
                    fontSize = 20.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(0.44f)
                        .widthIn(max = 360.dp)
                        .testTag("home-weather-status"),
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.End)
                    .widthIn(min = 360.dp, max = 430.dp)
                    .background(Color(0xA61A2026), RoundedCornerShape(6.dp))
                    .padding(horizontal = 28.dp, vertical = 22.dp)
                    .testTag("home-welcome-panel"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .width(5.dp)
                            .height(34.dp)
                            .background(TvFocusColor, RoundedCornerShape(2.dp)),
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = "欢迎入住",
                        color = Color.White,
                        fontSize = 27.sp,
                    )
                }
                homeDescriptionOrNull(hotel?.description.orEmpty())?.let { description ->
                    Text(
                        text = description,
                        color = Color(0xFFE1E5E8),
                        fontSize = 18.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("home-description"),
                    )
                }
                homeAddressOrNull(hotel?.address.orEmpty())?.let { address ->
                    Text(
                        text = address,
                        color = Color(0xFFE1E5E8),
                        fontSize = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("home-address"),
                    )
                }
                hotel?.phone?.takeIf(String::isNotBlank)?.let { phone ->
                    Text(
                        text = phone,
                        color = Color(0xFFE1E5E8),
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("home-phone"),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .testTag("home-tile-row"),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                HomeTile(
                    label = "酒店介绍",
                    testTag = "home-tile-hotel",
                    icon = Icons.Outlined.Home,
                    onClick = {},
                    focusRequester = tileFocusRequesters[0],
                    left = null,
                    right = tileFocusRequesters[1],
                )
                HomeTile(
                    label = "电视直播",
                    testTag = "home-tile-live",
                    icon = Icons.Outlined.LiveTv,
                    onClick = onLive,
                    focusRequester = tileFocusRequesters[1],
                    left = tileFocusRequesters[0],
                    right = tileFocusRequesters[2],
                )
                HomeTile(
                    label = "电影播放",
                    testTag = "home-tile-movie",
                    icon = Icons.Outlined.Movie,
                    onClick = { showDevelopmentDialog = true },
                    focusRequester = tileFocusRequesters[2],
                    left = tileFocusRequesters[1],
                    right = tileFocusRequesters[3],
                )
                HomeTile(
                    label = "公告信息",
                    testTag = "home-tile-announcements",
                    icon = Icons.Outlined.Campaign,
                    onClick = onAnnouncements,
                    focusRequester = tileFocusRequesters[3],
                    left = tileFocusRequesters[2],
                    right = null,
                )
            }
        }
    }

    if (showDevelopmentDialog) {
        DevelopmentDialog(onDismiss = { showDevelopmentDialog = false })
    }
}

@Composable
private fun RowScope.HomeTile(
    label: String,
    testTag: String,
    icon: ImageVector,
    onClick: () -> Unit,
    focusRequester: FocusRequester,
    left: FocusRequester?,
    right: FocusRequester?,
) {
    var focused by remember { mutableStateOf(false) }
    val contentColor = if (focused) Color(0xFF2A210E) else Color.White
    val tileShape = remember { RoundedCornerShape(6.dp) }
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxSize()
            .focusProperties {
                left?.let { this.left = it }
                right?.let { this.right = it }
            }
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { event ->
                val isConfirm = event.key == Key.Enter || event.key == Key.DirectionCenter
                if (isConfirm && event.type == KeyEventType.KeyUp) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .focusable()
            .clip(tileShape)
            .background(if (focused) TvFocusColor else Color(0xB31A2026))
            .pointerInput(onClick) { detectTapGestures(onTap = { onClick() }) }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            }
            .testTag(testTag)
            .tvFocusBorder(),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(31.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, color = contentColor, fontSize = 21.sp)
        }
    }
}

@Composable
private fun DevelopmentDialog(onDismiss: () -> Unit) {
    val confirmFocus = remember { FocusRequester() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        Column(
            modifier = Modifier
                .width(360.dp)
                .background(Color(0xF21A2026), RoundedCornerShape(6.dp))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Text("功能正在开发中", color = Color.White, fontSize = 26.sp)
            Button(
                onClick = onDismiss,
                modifier = Modifier.focusRequester(confirmFocus).tvFocusBorder(),
            ) {
                Text("确定", fontSize = 19.sp)
            }
        }
        LaunchedEffect(Unit) { confirmFocus.requestFocus() }
    }
}

@Composable
fun HomeBackgroundCarousel(
    galleryUrls: List<String>,
    credentials: TerminalCredentials?,
) {
    val validUrls = remember(galleryUrls, credentials) {
        authenticatedGalleryUrls(galleryUrls, credentials)
    }
    val context = LocalContext.current
    var index by remember(validUrls) { mutableStateOf(0) }
    var lastSuccessfulUrl by remember { mutableStateOf<String?>(null) }
    val requestedUrl = validUrls.getOrNull(index)

    LaunchedEffect(validUrls) {
        index = 0
        if (validUrls.isEmpty()) {
            lastSuccessfulUrl = null
            return@LaunchedEffect
        }
        while (validUrls.size > 1) {
            delay(8_000L)
            index = nextCarouselIndex(index, validUrls.size)
        }
    }

    if (credentials != null) {
        val headers = remember(credentials) {
            Headers.Builder()
                .add("Authorization", "Bearer ${credentials.token}")
                .add("X-Device-Id", credentials.deviceId)
                .build()
        }
        fun imageRequest(url: String) = ImageRequest.Builder(context)
            .data(url)
            .headers(headers)
            .build()

        Crossfade(
            targetState = lastSuccessfulUrl,
            animationSpec = tween(durationMillis = 900),
            label = "home-background",
        ) { displayedUrl ->
            displayedUrl?.let { url ->
                AsyncImage(
                    model = imageRequest(url),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        requestedUrl?.takeIf { it != lastSuccessfulUrl }?.let { url ->
            AsyncImage(
                model = imageRequest(url),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(0f),
                onSuccess = { lastSuccessfulUrl = url },
            )
        }
    }
}
