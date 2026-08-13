package com.example.iptv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.example.iptv.domain.Announcement

@Composable
fun AnnouncementDetailScreen(announcement: Announcement?, onBack: () -> Unit) {
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { backFocus.requestFocus() }
    BackHandler(onBack = onBack)
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101418)).padding(64.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(announcement?.title ?: "公告不存在", color = Color.White, fontSize = 36.sp)
            Button(
                onClick = onBack,
                modifier = Modifier.focusRequester(backFocus).tvFocusBorder(),
            ) { Text("返回公告列表") }
        }
        Text(
            text = announcement?.content ?: "该公告已不在当前发布配置中。",
            color = Color(0xFFE1E5E8),
            fontSize = 23.sp,
            lineHeight = 36.sp,
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
        )
    }
}
