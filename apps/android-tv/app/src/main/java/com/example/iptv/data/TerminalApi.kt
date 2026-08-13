package com.example.iptv.data

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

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

class RetryableConnectionException(message: String, cause: Throwable? = null) : IOException(message, cause)

class RegistrationRejectedException(message: String) : IOException(message)

class HttpTerminalApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : TerminalApi {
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
