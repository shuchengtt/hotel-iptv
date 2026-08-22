package com.example.iptv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.iptv.data.TerminalCredentials
import com.example.iptv.domain.VodTitle
import okhttp3.Headers

data class VodCategoryPresentation(val value: String, val label: String)

val vodCategories = listOf(
    VodCategoryPresentation("movie", "电影"),
    VodCategoryPresentation("tv_series", "电视剧"),
    VodCategoryPresentation("variety", "综艺"),
    VodCategoryPresentation("animation", "动漫"),
    VodCategoryPresentation("short_drama", "短剧"),
)

fun sortedVodTitles(titles: List<VodTitle>, category: String): List<VodTitle> =
    titles.filter { it.category == category }.sortedWith(compareBy(VodTitle::sortOrder, VodTitle::title))

@Composable
fun VodCatalogScreen(
    titles: List<VodTitle>,
    credentials: TerminalCredentials?,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
) {
    var selectedCategory by remember { mutableStateOf(vodCategories.first().value) }
    val visible = sortedVodTitles(titles, selectedCategory)
    BackHandler(onBack = onBack)
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF101418)).padding(48.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("电影播放", color = Color.White, fontSize = 36.sp)
            Button(onClick = onBack, modifier = Modifier.tvFocusBorder()) { Text("返回") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            vodCategories.forEach { item ->
                Button(
                    onClick = { selectedCategory = item.value },
                    modifier = Modifier.tvFocusBorder(if (item.value == selectedCategory) Color.White else TvFocusColor),
                ) { Text(item.label) }
            }
        }
        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("该分类暂无内容", color = Color(0xFFB8C0C8), fontSize = 24.sp)
            }
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                items(visible, key = VodTitle::id) { title ->
                    Button(
                        onClick = { onOpen(title.id) },
                        modifier = Modifier.size(width = 220.dp, height = 310.dp).tvFocusBorder(),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            VodCover(title.coverUrl, credentials, Modifier.fillMaxWidth().height(230.dp))
                            Text(title.title, color = Color.White, fontSize = 20.sp, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VodCover(url: String?, credentials: TerminalCredentials?, modifier: Modifier) {
    val context = LocalContext.current
    if (url.isNullOrBlank()) {
        Box(modifier.background(Color(0xFF30373D)), contentAlignment = Alignment.Center) {
            Text("IPTV", color = Color(0xFF9FA8AE), fontSize = 22.sp)
        }
        return
    }
    val request = remember(url, credentials) {
        val builder = ImageRequest.Builder(context).data(url)
        if (credentials != null) {
            builder.headers(
                Headers.Builder()
                    .add("Authorization", "Bearer ${credentials.token}")
                    .add("X-Device-Id", credentials.deviceId)
                    .build(),
            )
        }
        builder.build()
    }
    AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}
