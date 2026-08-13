package com.example.iptv.data

import java.io.IOException
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import com.example.iptv.domain.ConfigState
import com.example.iptv.domain.PublishedConfig
import com.example.iptv.domain.validate

sealed interface ConfigFetch {
    data object NotModified : ConfigFetch
    data class Updated(val payloadJson: String, val etag: String?) : ConfigFetch
}

interface ConfigGateway {
    suspend fun fetchConfig(
        serverUrl: String,
        credentials: TerminalCredentials,
        etag: String?,
    ): ConfigFetch

    suspend fun heartbeat(
        serverUrl: String,
        credentials: TerminalCredentials,
        request: HeartbeatRequest,
    )
}

interface ConfigRepository {
    val state: StateFlow<ConfigState>
    suspend fun loadCached()
    suspend fun refresh()
    suspend fun applyVersion(version: Long)
    fun start(scope: CoroutineScope)
    fun stop()
}

class DefaultConfigRepository(
    private val settings: TerminalSettings,
    private val cache: ConfigCache,
    private val gateway: ConfigGateway,
    private val events: ConfigEventSource,
    private val androidVersion: String,
    private val appVersion: String,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ConfigRepository {
    private val mutableState = MutableStateFlow<ConfigState>(ConfigState.Loading)
    override val state: StateFlow<ConfigState> = mutableState.asStateFlow()
    private var jobs: List<Job> = emptyList()

    override suspend fun loadCached() {
        val entity = cache.read()
        if (entity == null) {
            mutableState.value = if (settings.serverUrl.first() == null) {
                ConfigState.NeedsServerAddress
            } else {
                ConfigState.Loading
            }
            return
        }
        val config = decode(entity.payloadJson)
        if (config != null && config.version == entity.publicationVersion) {
            mutableState.value = ConfigState.Ready(config, stale = true)
        }
    }

    override suspend fun refresh() {
        val serverUrl = settings.serverUrl.first() ?: run {
            mutableState.value = ConfigState.NeedsServerAddress
            return
        }
        val credentials = settings.credentials.first() ?: run {
            if (mutableState.value !is ConfigState.Ready) {
                mutableState.value = ConfigState.Unavailable("终端尚未完成注册")
            }
            return
        }
        val current = (mutableState.value as? ConfigState.Ready)?.config
        try {
            when (val response = gateway.fetchConfig(serverUrl, credentials, current?.etag)) {
                ConfigFetch.NotModified -> if (current != null) {
                    mutableState.value = ConfigState.Ready(current, stale = false)
                }
                is ConfigFetch.Updated -> applyPayload(response.payloadJson, response.etag)
            }
        } catch (error: Exception) {
            val ready = mutableState.value as? ConfigState.Ready
            if (ready != null) {
                mutableState.value = ready.copy(stale = true)
            } else {
                mutableState.value = ConfigState.Unavailable(error.message ?: "配置暂时不可用")
            }
        }
    }

    override suspend fun applyVersion(version: Long) {
        val activeVersion = (mutableState.value as? ConfigState.Ready)?.config?.version ?: 0
        if (version <= activeVersion) return
        refresh()
    }

    override fun start(scope: CoroutineScope) {
        stop()
        jobs = listOf(
            scope.launch {
                loadCached()
                refresh()
                val serverUrl = settings.serverUrl.first() ?: return@launch
                val credentials = settings.credentials.first() ?: return@launch
                events.events(serverUrl, credentials)
                    .retryWhen { _, attempt ->
                        delay(min(30_000L, 1_000L * (1L shl min(attempt.toInt(), 5))))
                        true
                    }
                    .catch { }
                    .collect(::applyVersion)
            },
            scope.launch {
                while (true) {
                    delay(30_000)
                    sendHeartbeat()
                }
            },
        )
    }

    override fun stop() {
        jobs.forEach(Job::cancel)
        jobs = emptyList()
    }

    private suspend fun sendHeartbeat() {
        val serverUrl = settings.serverUrl.first() ?: return
        val credentials = settings.credentials.first() ?: return
        val ready = mutableState.value as? ConfigState.Ready
        runCatching {
            gateway.heartbeat(
                serverUrl,
                credentials,
                HeartbeatRequest(
                    androidVersion = androidVersion,
                    appVersion = appVersion,
                    configurationVersion = ready?.config?.version,
                ),
            )
        }
    }

    private suspend fun applyPayload(payloadJson: String, responseEtag: String?) {
        val config = decode(payloadJson) ?: throw IOException("服务器返回的配置无效")
        if (responseEtag != null && config.etag != responseEtag) {
            throw IOException("配置 ETag 不一致")
        }
        val currentVersion = (mutableState.value as? ConfigState.Ready)?.config?.version ?: 0
        if (config.version < currentVersion) return
        cache.replace(
            ConfigEntity(
                publicationVersion = config.version,
                etag = config.etag,
                payloadJson = payloadJson,
            ),
        )
        mutableState.value = ConfigState.Ready(config, stale = false)
    }

    private fun decode(payload: String): PublishedConfig? = try {
        json.decodeFromString<PublishedConfig>(payload).validate()
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
