package com.example.iptv.data

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

@Serializable
data class ConfigPublishedEvent(val type: String, val version: Long? = null)

interface ConfigEventSource {
    fun events(serverUrl: String, credentials: TerminalCredentials): Flow<Long>
}

class ConfigSocket(
    private val client: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ConfigEventSource {
    override fun events(serverUrl: String, credentials: TerminalCredentials): Flow<Long> = callbackFlow {
        val closedByCollector = AtomicBoolean(false)
        val websocketUrl = serverUrl
            .replaceFirst("https://", "wss://", ignoreCase = true)
            .replaceFirst("http://", "ws://", ignoreCase = true)
        val device = URLEncoder.encode(credentials.deviceId, StandardCharsets.UTF_8.name())
        val token = URLEncoder.encode(credentials.token, StandardCharsets.UTF_8.name())
        val request = Request.Builder().url("$websocketUrl/ws/terminal?device_id=$device&token=$token").build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = runCatching { json.decodeFromString<ConfigPublishedEvent>(text) }.getOrNull()
                if (event?.type == "config_published" && event.version != null) trySend(event.version)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!closedByCollector.get()) close(t)
            }
        })
        val pingJob = launch {
            while (true) {
                delay(30_000)
                if (!socket.send("{\"type\":\"ping\"}")) break
            }
        }
        awaitClose {
            pingJob.cancel()
            closedByCollector.set(true)
            socket.close(1000, "client closing")
        }
    }
}
