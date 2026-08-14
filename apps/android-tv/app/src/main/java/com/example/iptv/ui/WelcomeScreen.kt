package com.example.iptv.ui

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import com.example.iptv.data.TerminalCredentials
import com.example.iptv.data.WeatherState
import com.example.iptv.domain.PublishedConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Headers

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
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { firstFocus.requestFocus() }
    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF101418))) {
        hotel?.galleryUrls?.firstOrNull()?.let { url ->
            val headers = Headers.Builder().apply {
                credentials?.let {
                    add("Authorization", "Bearer ${it.token}")
                    add("X-Device-Id", it.deviceId)
                }
            }.build()
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(url).headers(headers).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(modifier = Modifier.fillMaxSize().background(Color(0xA6000000)))
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 80.dp, vertical = 64.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(hotel?.name ?: "酒店 IPTV", color = Color.White, fontSize = 48.sp)
                Text(hotel?.welcomeMessage.orEmpty(), color = Color(0xFFE8ECEF), fontSize = 25.sp)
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
private fun WelcomeButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, modifier = modifier.tvFocusBorder()) {
        Text(label, fontSize = 21.sp, modifier = Modifier.padding(8.dp))
    }
}
