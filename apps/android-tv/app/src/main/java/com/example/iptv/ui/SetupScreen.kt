package com.example.iptv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.example.iptv.data.ServerAddress
import com.example.iptv.data.SettingsStore

@Composable
fun SetupScreen(
    initialUrl: String = SettingsStore.EMULATOR_DEFAULT_URL,
    connecting: Boolean = false,
    serverError: String? = null,
    onConnect: (String) -> Unit,
) {
    var url by remember { mutableStateOf(initialUrl) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var inputFocused by remember { mutableStateOf(false) }
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { initialFocus.requestFocus() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101418))
            .padding(horizontal = 96.dp, vertical = 72.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Text("连接 IPTV 服务器", fontSize = 36.sp, color = Color.White)
        Text("服务器地址", fontSize = 20.sp, color = Color(0xFFB8C0C8))
        BasicTextField(
            value = url,
            onValueChange = {
                url = it
                validationError = null
            },
            enabled = !connecting,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 22.sp),
            modifier = Modifier
                .width(720.dp)
                .focusRequester(initialFocus)
                .onFocusChanged { inputFocused = it.isFocused }
                .border(2.dp, if (inputFocused) Color.White else Color(0xFF56616B))
                .background(Color(0xFF20262C))
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .focusable(),
        )
        val error = validationError ?: serverError
        if (error != null) Text(error, color = Color(0xFFFFB4AB), fontSize = 18.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(
                modifier = Modifier.tvFocusBorder(),
                enabled = !connecting,
                onClick = {
                    runCatching { ServerAddress.normalize(url) }
                        .onSuccess(onConnect)
                        .onFailure { validationError = it.message }
                },
            ) {
                Text(if (connecting) "正在连接" else "连接服务器")
            }
        }
    }
}
