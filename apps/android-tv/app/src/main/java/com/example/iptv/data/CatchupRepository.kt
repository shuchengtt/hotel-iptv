package com.example.iptv.data

import java.time.Instant
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

interface CatchupGateway {
    suspend fun fetchCatchupRanges(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
    ): CatchupRanges

    suspend fun fetchCatchupManifest(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
        start: Instant,
    ): CatchupManifest
}

interface CatchupRepository {
    suspend fun fetchRanges(channelId: String): CatchupRanges
    suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest
}

class DefaultCatchupRepository(
    private val settings: TerminalSettings,
    private val gateway: CatchupGateway,
) : CatchupRepository {
    override suspend fun fetchRanges(channelId: String): CatchupRanges {
        val source = source()
        return gateway.fetchCatchupRanges(source.serverUrl, source.credentials, channelId)
    }

    override suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest {
        val source = source()
        return gateway.fetchCatchupManifest(source.serverUrl, source.credentials, channelId, start)
            .resolvePlaybackUrls(source.serverUrl)
    }

    private suspend fun source(): CatchupSource {
        val serverUrl = settings.serverUrl.first()
        val credentials = settings.credentials.first()
        if (serverUrl == null || credentials == null) {
            throw CatchupApiException(CatchupError.fromBackend("TERMINAL_NOT_READY"))
        }
        return CatchupSource(ServerAddress.normalize(serverUrl), credentials)
    }
}

private data class CatchupSource(
    val serverUrl: String,
    val credentials: TerminalCredentials,
)

private fun CatchupManifest.resolvePlaybackUrls(serverOrigin: String): CatchupManifest = copy(
    blocks = blocks.map { block ->
        block.copy(url = resolvePlaybackUrl(serverOrigin, block.url))
    },
)

private fun resolvePlaybackUrl(serverOrigin: String, playbackPath: String): String {
    if (
        !playbackPath.startsWith('/') ||
        playbackPath.startsWith("//") ||
        playbackPath.contains('#') ||
        playbackPath.any { it.code <= 0x1f || it.code == 0x7f }
    ) {
        throw MalformedCatchupResponseException("服务器返回的回看地址无效")
    }
    val origin = ServerAddress.normalize(serverOrigin).toHttpUrlOrNull()
        ?: throw MalformedCatchupResponseException("服务器地址无效")
    if (!hasValidPercentEncoding(playbackPath)) {
        throw MalformedCatchupResponseException("服务器返回的回看地址无效")
    }
    val resolved = origin.resolve(playbackPath)
        ?: throw MalformedCatchupResponseException("服务器返回的回看地址无效")
    if (
        resolved.scheme != origin.scheme ||
        resolved.host != origin.host ||
        resolved.port != origin.port ||
        resolved.encodedPath != "/playback/get" ||
        resolved.query.isNullOrBlank()
    ) {
        throw MalformedCatchupResponseException("服务器返回的回看地址无效")
    }
    return resolved.toString()
}

private fun hasValidPercentEncoding(value: String): Boolean = value.indices
    .filter { value[it] == '%' }
    .all { index ->
        index + 2 < value.length && value[index + 1].digitToIntOrNull(16) != null && value[index + 2].digitToIntOrNull(16) != null
    }
