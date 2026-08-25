package com.example.iptv.ui

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.Modifier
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
import com.example.iptv.domain.Channel
import com.example.iptv.IptvApplication
import com.example.iptv.player.Media3PlaybackEngineFactory
import com.example.iptv.player.PlaybackStatus
import com.example.iptv.player.PlayerController

@Composable
fun LiveTvScreen(
    channels: List<Channel>,
    onOpenCatchup: (String) -> Unit,
    onBack: () -> Unit,
) {
    if (channels.isEmpty()) {
        StatusScreen("当前发布配置没有可播放频道")
        return
    }
    val context = LocalContext.current
    val application = context.applicationContext as IptvApplication
    val scope = rememberCoroutineScope()
    val keyFocus = remember { FocusRequester() }
    val actionFocus = remember { FocusRequester() }
    val controller = remember(channels) {
        PlayerController(
            channels = channels,
            engineFactory = Media3PlaybackEngineFactory(context),
            scope = scope,
            diagnosticSink = application.playbackDiagnostics,
        )
    }
    val state by controller.state.collectAsStateWithLifecycle()
    val activePlayer by controller.activePlayer.collectAsStateWithLifecycle()
    var actionLayerVisible by remember { mutableStateOf(false) }
    DisposableEffect(controller) { onDispose(controller::release) }
    LaunchedEffect(Unit) { keyFocus.requestFocus() }
    LaunchedEffect(actionLayerVisible) {
        if (actionLayerVisible) actionFocus.requestFocus() else keyFocus.requestFocus()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(keyFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                if (actionLayerVisible) {
                    return@onPreviewKeyEvent when (event.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER -> false
                        KeyEvent.KEYCODE_MENU,
                        KeyEvent.KEYCODE_BACK -> {
                            actionLayerVisible = false
                            true
                        }
                        KeyEvent.KEYCODE_CHANNEL_UP,
                        KeyEvent.KEYCODE_CHANNEL_DOWN,
                        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> true
                        else -> true
                    }
                }
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_CHANNEL_UP -> controller.channelUp()
                    KeyEvent.KEYCODE_CHANNEL_DOWN -> controller.channelDown()
                    KeyEvent.KEYCODE_DPAD_UP -> if (state.channelListVisible) return@onPreviewKeyEvent false else controller.channelUp()
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (state.channelListVisible) return@onPreviewKeyEvent false else controller.channelDown()
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU -> {
                        if (!state.channelListVisible) actionLayerVisible = true
                        else return@onPreviewKeyEvent false
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        if (actionLayerVisible) actionLayerVisible = false else onBack()
                    }
                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                        controller.onDigit(event.nativeKeyEvent.keyCode - KeyEvent.KEYCODE_0)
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
                    setKeepContentOnPlayerReset(true)
                    // PlayerView defaults to SurfaceView, avoiding the extra GPU copy of TextureView.
                    player = activePlayer
                    keepScreenOn = true
                }
            },
            update = { it.player = activePlayer },
            modifier = Modifier.fillMaxSize(),
        )
        if (state.overlayVisible || state.status != PlaybackStatus.PLAYING) {
            Column(
                modifier = Modifier.align(Alignment.TopStart).background(Color(0xCC101418)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("${state.channel.number}  ${state.channel.name}", color = Color.White, fontSize = 28.sp)
                when (state.status) {
                    PlaybackStatus.CONNECTING -> Text("正在连接", color = Color(0xFFE1E5E8))
                    PlaybackStatus.ERROR -> {
                        Text("信号中断", color = Color(0xFFFFB4AB))
                        Button(onClick = controller::retry, modifier = Modifier.tvFocusBorder()) { Text("重试") }
                    }
                    PlaybackStatus.PLAYING -> Unit
                }
                if (state.numericInput.isNotEmpty()) Text("频道 ${state.numericInput}", color = Color.White)
            }
        }
        if (state.channelListVisible) {
            LazyColumn(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(360.dp)
                    .fillMaxHeight()
                    .background(Color(0xEE101418))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Text("频道列表", color = Color.White, fontSize = 26.sp, modifier = Modifier.padding(12.dp)) }
                items(controller.channels, key = { it.id }) { channel ->
                    Button(
                        onClick = { controller.select(channel.id) },
                        modifier = Modifier.fillMaxWidth().tvFocusBorder(),
                    ) {
                        Text("${channel.number}  ${channel.name}", modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (actionLayerVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(360.dp)
                    .background(Color(0xEE101418))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                liveActionLabels.forEachIndexed { index, label ->
                    Button(
                        onClick = {
                            when (label) {
                                "频道列表" -> {
                                    actionLayerVisible = false
                                    controller.toggleChannelList()
                                }
                                "回看" -> releaseLiveThenOpenCatchup(
                                    releaseLive = controller::release,
                                    openCatchup = { onOpenCatchup(state.channel.id) },
                                )
                                "返回首页" -> {
                                    controller.release()
                                    onBack()
                                }
                            }
                        },
                        modifier = Modifier
                            .then(if (index == initialLiveActionFocus()) Modifier.focusRequester(actionFocus) else Modifier)
                            .fillMaxWidth()
                            .tvFocusBorder(),
                    ) { Text(label, modifier = Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}
