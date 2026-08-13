package com.example.iptv.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

object Routes {
    const val SETUP = "setup"
    const val WELCOME = "welcome"
    const val LIVE = "live"
    const val HOTEL = "hotel"
    const val ANNOUNCEMENTS = "announcements"
    const val ANNOUNCEMENT_DETAIL = "announcements/{announcementId}"
    const val POST_REGISTRATION_START = WELCOME

    val all = setOf(SETUP, WELCOME, LIVE, HOTEL, ANNOUNCEMENTS, ANNOUNCEMENT_DETAIL)

    fun announcementDetail(id: String) = "announcements/$id"
}

@Composable
fun IptvApp(startDestination: String = Routes.POST_REGISTRATION_START) {
    val navController = rememberNavController()
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            NavHost(navController = navController, startDestination = startDestination) {
                composable(Routes.SETUP) { PlaceholderScreen("连接服务器") }
                composable(Routes.WELCOME) { PlaceholderScreen("欢迎使用酒店 IPTV") }
                composable(Routes.LIVE) { PlaceholderScreen("电视直播") }
                composable(Routes.HOTEL) { PlaceholderScreen("酒店介绍") }
                composable(Routes.ANNOUNCEMENTS) { PlaceholderScreen("酒店公告") }
                composable(Routes.ANNOUNCEMENT_DETAIL) { PlaceholderScreen("公告详情") }
            }
        }
    }
}

@Composable
private fun PlaceholderScreen(title: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = title, color = Color.White)
    }
}
