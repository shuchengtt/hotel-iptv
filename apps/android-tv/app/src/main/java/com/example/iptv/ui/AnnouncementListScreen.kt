package com.example.iptv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.example.iptv.domain.PublishedConfig
import java.time.Instant

fun activeAnnouncements(config: PublishedConfig, now: Instant = Instant.now()): List<Announcement> =
    config.announcements
        .filter { item ->
            val start = runCatching { Instant.parse(item.startsAt) }.getOrNull()
            val end = runCatching { Instant.parse(item.endsAt) }.getOrNull()
            start != null && end != null && !now.isBefore(start) && now.isBefore(end)
        }
        .sortedWith(compareByDescending<Announcement> { Instant.parse(it.startsAt) }.thenBy { it.sortOrder })

@Composable
fun AnnouncementListScreen(
    announcements: List<Announcement>,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
) {
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(announcements) { initialFocus.requestFocus() }
    BackHandler(onBack = onBack)
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101418)).padding(64.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("酒店公告", color = Color.White, fontSize = 38.sp)
            Button(
                onClick = onBack,
                modifier = if (announcements.isEmpty()) {
                    Modifier.focusRequester(initialFocus).tvFocusBorder()
                } else {
                    Modifier.tvFocusBorder()
                },
            ) { Text("返回") }
        }
        if (announcements.isEmpty()) {
            Text("暂无有效公告", color = Color(0xFFB8C0C8), fontSize = 22.sp)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(announcements, key = { it.id }) { item ->
                    val modifier = if (item.id == announcements.first().id) {
                        Modifier.fillMaxWidth().focusRequester(initialFocus).tvFocusBorder()
                    } else {
                        Modifier.fillMaxWidth().tvFocusBorder()
                    }
                    Button(onClick = { onOpen(item.id) }, modifier = modifier) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(item.title, fontSize = 23.sp)
                            if (item.summary.isNotBlank()) Text(item.summary, fontSize = 17.sp, color = Color(0xFFD5DBDF))
                        }
                    }
                }
            }
        }
    }
}
