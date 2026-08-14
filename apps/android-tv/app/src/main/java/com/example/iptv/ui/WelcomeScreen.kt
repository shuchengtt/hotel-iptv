package com.example.iptv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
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
    onLive: () -> Unit,
    onHotel: () -> Unit,
    onAnnouncements: () -> Unit,
    onRefresh: () -> Unit,
) {
    val hotel = config.hotel
    val weather by weatherState.collectAsStateWithLifecycle()
    val localTime by produceState(initialValue = LocalTime.now()) {
        val now = LocalTime.now()
        val elapsedMillis = now.second * 1_000L + now.nano / 1_000_000L
        delay(60_000L - elapsedMillis)
        while (true) {
            value = LocalTime.now()
            delay(60_000L)
        }
    }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { firstFocus.requestFocus() }
    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF101418))) {
        HomeBackgroundCarousel(hotel?.galleryUrls.orEmpty(), credentials)
        Box(modifier = Modifier.fillMaxSize().background(Color(0xA6000000)))
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 80.dp, vertical = 64.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(hotel?.name ?: "酒店 IPTV", color = Color.White, fontSize = 48.sp)
                Text(hotel?.welcomeMessage.orEmpty(), color = Color(0xFFE8ECEF), fontSize = 25.sp)
                homeDescriptionOrNull(hotel?.description.orEmpty())?.let { description ->
                    Text(
                        text = description,
                        color = Color(0xFFE1E5E8),
                        fontSize = 21.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                homeAddressOrNull(hotel?.address.orEmpty())?.let { address ->
                    Text(text = address, color = Color(0xFFE1E5E8), fontSize = 21.sp)
                }
                Text(
                    text = "${formatHomeWeather(weather)} | ${formatHomeTime(localTime)}",
                    color = Color(0xFFE8ECEF),
                    fontSize = 21.sp,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
            ) {
                WelcomeButton("电视直播", onLive, Modifier.focusRequester(firstFocus))
                WelcomeButton("酒店介绍", onHotel)
                WelcomeButton("酒店公告", onAnnouncements)
                WelcomeButton("刷新配置", onRefresh)
            }
        }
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

@Composable
private fun WelcomeButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, modifier = modifier.tvFocusBorder()) {
        Text(label, fontSize = 21.sp, modifier = Modifier.padding(8.dp))
    }
}
