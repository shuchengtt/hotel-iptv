package com.example.iptv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.example.iptv.SessionState
import com.example.iptv.IptvApplication
import com.example.iptv.data.TerminalCredentials
import com.example.iptv.data.WeatherState
import com.example.iptv.data.VodResumeStorage
import com.example.iptv.domain.ConfigState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow

object Routes {
    const val SETUP = "setup"
    const val WELCOME = "welcome"
    const val LIVE = "live"
    const val CATCHUP = "catchup/{channelId}"
    const val HOTEL = "hotel"
    const val ANNOUNCEMENTS = "announcements"
    const val ANNOUNCEMENT_DETAIL = "announcements/{announcementId}"
    const val VOD = "vod"
    const val VOD_DETAIL = "vod/{titleId}"
    const val VOD_PLAYER = "vod/{titleId}/{episodeId}/play"
    const val POST_REGISTRATION_START = WELCOME
    val all = setOf(SETUP, WELCOME, LIVE, CATCHUP, HOTEL, ANNOUNCEMENTS, ANNOUNCEMENT_DETAIL, VOD, VOD_DETAIL, VOD_PLAYER)
    fun announcementDetail(id: String) = "announcements/$id"
    fun vodDetail(id: String) = "vod/$id"
    fun vodPlayer(titleId: String, episodeId: String) = "vod/$titleId/$episodeId/play"
    fun catchup(channelId: String) = "catchup/$channelId"
}

@Composable
fun IptvApp(
    session: StateFlow<SessionState>,
    credentials: Flow<TerminalCredentials?>,
    configState: StateFlow<ConfigState>,
    weatherState: StateFlow<WeatherState>,
    vodResumeStore: VodResumeStorage,
    onConnect: (String) -> Unit,
    onRefresh: () -> Unit,
    onChangeServer: () -> Unit,
) {
    val currentSession by session.collectAsStateWithLifecycle()
    val currentCredentials by credentials.collectAsStateWithLifecycle(initialValue = null)
    val currentConfig by configState.collectAsStateWithLifecycle()
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            when {
                currentSession.needsSetup -> SetupScreen(
                    connecting = currentSession.connecting,
                    serverError = currentSession.setupError,
                    onConnect = onConnect,
                )
                currentConfig is ConfigState.Ready -> PublishedNavigation(
                    state = currentConfig as ConfigState.Ready,
                    credentials = currentCredentials,
                    weatherState = weatherState,
                    vodResumeStore = vodResumeStore,
                )
                currentConfig is ConfigState.Unavailable -> UnavailableScreen(
                    reason = (currentConfig as ConfigState.Unavailable).reason,
                    onRetry = onRefresh,
                    onChangeServer = onChangeServer,
                )
                else -> StatusScreen("正在获取酒店配置")
            }
        }
    }
}

@Composable
private fun PublishedNavigation(
    state: ConfigState.Ready,
    credentials: TerminalCredentials?,
    weatherState: StateFlow<WeatherState>,
    vodResumeStore: VodResumeStorage,
) {
    val nav = rememberNavController()
    val application = LocalContext.current.applicationContext as IptvApplication
    LaunchedEffect(state.config.version) {
        vodResumeStore.prune(state.config.vod.flatMap { it.episodes }.map { it.id }.toSet())
    }
    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(navController = nav, startDestination = Routes.WELCOME) {
            composable(Routes.WELCOME) {
                WelcomeScreen(
                    config = state.config,
                    credentials = credentials,
                    weatherState = weatherState,
                    onLive = { nav.navigate(Routes.LIVE) },
                    onAnnouncements = { nav.navigate(Routes.ANNOUNCEMENTS) },
                    onVod = { nav.navigate(Routes.VOD) },
                )
            }
            composable(Routes.LIVE) {
                LiveTvScreen(
                    channels = state.config.channels,
                    onOpenCatchup = { channelId -> nav.navigate(Routes.catchup(channelId)) },
                    onBack = nav::popBackStack,
                )
            }
            composable(Routes.CATCHUP) { entry ->
                val channelId = entry.arguments?.getString("channelId")
                if (channelId != null && state.config.channels.any { it.id == channelId }) {
                    CatchupScreen(
                        channels = state.config.channels,
                        startChannelId = channelId,
                        repository = application.catchupRepository,
                        onBackToLive = {
                            nav.navigate(Routes.LIVE) {
                                popUpTo(Routes.LIVE) { inclusive = true }
                            }
                        },
                    )
                } else {
                    StatusScreen("回看频道不存在")
                }
            }
            composable(Routes.HOTEL) { HotelScreen(state.config.hotel, nav::popBackStack) }
            composable(Routes.ANNOUNCEMENTS) {
                AnnouncementListScreen(
                    announcements = activeAnnouncements(state.config),
                    onOpen = { nav.navigate(Routes.announcementDetail(it)) },
                    onBack = nav::popBackStack,
                )
            }
            composable(Routes.ANNOUNCEMENT_DETAIL) { entry ->
                val id = entry.arguments?.getString("announcementId")
                AnnouncementDetailScreen(
                    announcement = state.config.announcements.firstOrNull { it.id == id },
                    onBack = nav::popBackStack,
                )
            }
            composable(Routes.VOD) {
                VodCatalogScreen(
                    titles = state.config.vod,
                    credentials = credentials,
                    onOpen = { nav.navigate(Routes.vodDetail(it)) },
                    onBack = nav::popBackStack,
                )
            }
            composable(Routes.VOD_DETAIL) { entry ->
                val title = state.config.vod.firstOrNull { it.id == entry.arguments?.getString("titleId") }
                VodDetailScreen(
                    title = title,
                    credentials = credentials,
                    resumeStore = vodResumeStore,
                    onPlay = { episodeId -> title?.let { nav.navigate(Routes.vodPlayer(it.id, episodeId)) } },
                    onBack = nav::popBackStack,
                )
            }
            composable(Routes.VOD_PLAYER) { entry ->
                val title = state.config.vod.firstOrNull { it.id == entry.arguments?.getString("titleId") }
                val episodeId = entry.arguments?.getString("episodeId")
                if (title != null && episodeId != null && title.episodes.any { it.id == episodeId }) {
                    VodPlayerScreen(title, episodeId, vodResumeStore, nav::popBackStack)
                } else {
                    StatusScreen("点播内容不存在")
                }
            }
        }
        if (state.stale) {
            Text(
                text = "当前使用最近一次已发布配置",
                color = Color(0xFFFFD166),
                fontSize = 16.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(24.dp),
            )
        }
    }
}

@Composable
fun StatusScreen(message: String) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101418)),
        contentAlignment = Alignment.Center,
    ) { Text(message, color = Color.White, fontSize = 28.sp) }
}

@Composable
private fun UnavailableScreen(reason: String, onRetry: () -> Unit, onChangeServer: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101418)).padding(96.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("暂时无法获取配置", color = Color.White, fontSize = 34.sp)
        Text(reason, color = Color(0xFFB8C0C8), fontSize = 20.sp, modifier = Modifier.padding(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onClick = onRetry, modifier = Modifier.tvFocusBorder()) { Text("重新连接") }
            Button(onClick = onChangeServer, modifier = Modifier.tvFocusBorder()) { Text("修改服务器地址") }
        }
    }
}
