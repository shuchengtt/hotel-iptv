package com.example.iptv.data

import java.time.Instant
import kotlinx.coroutines.flow.first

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
    }

    private suspend fun source(): CatchupSource {
        val serverUrl = settings.serverUrl.first()
        val credentials = settings.credentials.first()
        if (serverUrl == null || credentials == null) {
            throw CatchupApiException(CatchupError.fromBackend("TERMINAL_NOT_READY"))
        }
        return CatchupSource(serverUrl, credentials)
    }
}

private data class CatchupSource(
    val serverUrl: String,
    val credentials: TerminalCredentials,
)
