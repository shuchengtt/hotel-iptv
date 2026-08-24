package com.example.iptv.data

import java.io.IOException
import java.net.URI
import java.time.Instant
import java.util.concurrent.TimeUnit
import com.example.iptv.player.PlaybackDiagnostic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl

object ServerAddress {
    fun normalize(input: String): String {
        val trimmed = input.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "请输入服务器地址" }
        val uri = runCatching { URI(trimmed) }
            .getOrElse { throw IllegalArgumentException("服务器地址格式不正确") }
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
            "服务器地址仅支持 HTTP 或 HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "服务器地址必须包含主机名或 IP" }
        require(uri.userInfo == null && uri.query == null && uri.fragment == null) {
            "服务器地址不能包含账号、参数或片段"
        }
        val path = uri.path.orEmpty()
        require(path.isEmpty() || path == "/") { "请输入服务器根地址，不要附加接口路径" }
        return URI(
            uri.scheme.lowercase(),
            null,
            uri.host,
            uri.port,
            null,
            null,
            null,
        ).toString().trimEnd('/')
    }
}

interface TerminalApi {
    suspend fun register(serverUrl: String, installationId: String, appVersion: String): RegistrationResult
}

class RetryableConnectionException(
    message: String,
    cause: Throwable? = null,
    val diagnosticCode: String? = null,
    val diagnosticMessage: String? = null,
) : IOException(message, cause)

class RegistrationRejectedException(message: String) : IOException(message)

class HttpTerminalApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : TerminalApi, ConfigGateway, WeatherGateway, CatchupGateway {
    override suspend fun register(
        serverUrl: String,
        installationId: String,
        appVersion: String,
    ): RegistrationResult = withContext(Dispatchers.IO) {
        val baseUrl = ServerAddress.normalize(serverUrl)
        val body = json.encodeToString(RegisterRequest(installationId, appVersion))
            .toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("$baseUrl/api/v1/terminal/register")
            .post(body)
            .build()
        val response = try {
            client.newCall(request).execute()
        } catch (error: IOException) {
            throw RetryableConnectionException("无法连接服务器，请检查网络和地址", error)
        }
        response.use {
            if (it.code >= 500) throw RetryableConnectionException("服务器暂时不可用，请稍后重试")
            if (!it.isSuccessful) throw RegistrationRejectedException("终端注册失败（${it.code}）")
            val payload = it.body?.string().orEmpty()
            val value = runCatching { json.decodeFromString<RegisterResponse>(payload) }
                .getOrElse { error -> throw RegistrationRejectedException("服务器返回的注册信息无效：${error.message}") }
            RegistrationResult(value.deviceId, value.token, value.alreadyRegistered)
        }
    }

    override suspend fun fetchConfig(
        serverUrl: String,
        credentials: TerminalCredentials,
        etag: String?,
    ): ConfigFetch = withContext(Dispatchers.IO) {
        val builder = authorizedRequest(serverUrl, credentials, "/api/v1/terminal/config")
        if (etag != null) builder.header("If-None-Match", etag)
        execute(builder.get().build()).use { response ->
            if (response.code == 304) return@withContext ConfigFetch.NotModified
            if (response.code >= 500) throw RetryableConnectionException("配置服务暂时不可用")
            if (!response.isSuccessful) throw RegistrationRejectedException("获取配置失败（${response.code}）")
            ConfigFetch.Updated(
                payloadJson = response.body?.string().orEmpty(),
                etag = response.header("ETag"),
            )
        }
    }

    override suspend fun heartbeat(
        serverUrl: String,
        credentials: TerminalCredentials,
        request: HeartbeatRequest,
    ): Unit = withContext(Dispatchers.IO) {
        val body = json.encodeToString(request).toRequestBody(JSON_MEDIA_TYPE)
        execute(
            authorizedRequest(serverUrl, credentials, "/api/v1/terminal/heartbeat")
                .post(body)
                .build(),
        ).use { response ->
            if (response.code >= 500) throw RetryableConnectionException("心跳服务暂时不可用")
            if (!response.isSuccessful) throw RegistrationRejectedException("终端心跳失败（${response.code}）")
        }
    }

    override suspend fun fetchWeather(
        serverUrl: String,
        credentials: TerminalCredentials,
    ): WeatherResponse = withContext(Dispatchers.IO) {
        execute(
            authorizedRequest(serverUrl, credentials, "/api/v1/terminal/weather")
                .get()
                .build(),
        ).use { response ->
            if (response.code >= 500) throw RetryableConnectionException("天气服务暂时不可用")
            if (!response.isSuccessful) throw RegistrationRejectedException("获取天气失败（${response.code}）")
            val payload = response.body?.string().orEmpty()
            val value = runCatching { json.decodeFromString<WeatherResponse>(payload) }
                .getOrElse { error -> throw RegistrationRejectedException("服务器返回的天气信息无效：${error.message}") }
            if (value.available && (
                    value.city.isNullOrBlank() ||
                    value.condition.isNullOrBlank() ||
                    value.temperatureC == null
                )
            ) {
                throw RegistrationRejectedException("服务器返回的天气信息不完整")
            }
            value
        }
    }

    override suspend fun fetchCatchupRanges(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
    ): CatchupRanges = withContext(Dispatchers.IO) {
        execute(authorizedRequest(serverUrl, credentials, catchupUrl(serverUrl, channelId, "ranges")).get().build()).use {
            response ->
            parseCatchupResponse(response) { payload ->
                json.decodeFromString<CatchupRangesPayload>(payload).toDomain()
            }
        }
    }

    override suspend fun fetchCatchupManifest(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
        start: Instant,
    ): CatchupManifest = withContext(Dispatchers.IO) {
        execute(
            authorizedRequest(serverUrl, credentials, catchupUrl(serverUrl, channelId, "manifest", start))
                .get()
                .build(),
        ).use { response ->
            parseCatchupResponse(response) { payload ->
                json.decodeFromString<CatchupManifestPayload>(payload).toDomain()
            }
        }
    }

    suspend fun reportPlaybackDiagnostic(
        serverUrl: String,
        credentials: TerminalCredentials,
        diagnostic: PlaybackDiagnostic,
    ): Unit = withContext(Dispatchers.IO) {
        val body = json.encodeToString(diagnostic).toRequestBody(JSON_MEDIA_TYPE)
        execute(
            authorizedRequest(serverUrl, credentials, "/api/v1/terminal/playback-diagnostics")
                .post(body)
                .build(),
        ).use { response ->
            if (!response.isSuccessful) throw IOException("上报播放诊断失败（${response.code}）")
        }
    }

    private fun authorizedRequest(
        serverUrl: String,
        credentials: TerminalCredentials,
        path: String,
    ): Request.Builder = Request.Builder()
        .url("${ServerAddress.normalize(serverUrl)}$path")
        .header("Authorization", "Bearer ${credentials.token}")
        .header("X-Device-Id", credentials.deviceId)

    private fun authorizedRequest(
        serverUrl: String,
        credentials: TerminalCredentials,
        url: okhttp3.HttpUrl,
    ): Request.Builder = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer ${credentials.token}")
        .header("X-Device-Id", credentials.deviceId)

    private fun catchupUrl(
        serverUrl: String,
        channelId: String,
        endpoint: String,
        start: Instant? = null,
    ): okhttp3.HttpUrl = ServerAddress.normalize(serverUrl).toHttpUrl().newBuilder()
        .addPathSegments("api/v1/terminal/channels")
        .addPathSegment(channelId)
        .addPathSegments("catchup/$endpoint")
        .apply { start?.let { addQueryParameter("start", it.toString()) } }
        .build()

    private fun <T> parseCatchupResponse(
        response: okhttp3.Response,
        decode: (String) -> T,
    ): T {
        val payload = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val detail = runCatching { json.decodeFromString<CatchupErrorPayload>(payload).detail }
                .getOrNull()
            if (response.code >= 500) {
                throw RetryableConnectionException(
                    message = "回看服务暂时不可用",
                    diagnosticCode = detail?.code,
                    diagnosticMessage = detail?.message,
                )
            }
            if (!detail?.code.isNullOrBlank()) throw CatchupApiException(CatchupError.fromBackend(requireNotNull(detail.code)))
            throw CatchupApiException(CatchupError.fromBackend("HTTP_${response.code}"))
        }
        return runCatching { decode(payload) }
            .getOrElse { error -> throw MalformedCatchupResponseException("服务器返回的回看信息无效", error) }
    }

    private fun execute(request: Request): okhttp3.Response = try {
        client.newCall(request).execute()
    } catch (error: IOException) {
        throw RetryableConnectionException("无法连接服务器，请检查网络和地址", error)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

class RegistrationCoordinator(
    private val settings: SettingsStore,
    private val api: TerminalApi,
    private val appVersion: String,
) {
    suspend fun register(serverUrl: String): TerminalCredentials {
        val normalized = ServerAddress.normalize(serverUrl)
        settings.saveServerUrl(normalized)
        settings.credentials.first()?.let { return it }
        val installationId = settings.ensureInstallationId()
        val response = api.register(normalized, installationId, appVersion)
        val token = response.token ?: throw RegistrationRejectedException(
            "该安装已注册但本机缺少令牌，请在管理端删除此终端后重试",
        )
        val credentials = TerminalCredentials(response.deviceId, token)
        settings.saveCredentials(credentials)
        return credentials
    }
}
