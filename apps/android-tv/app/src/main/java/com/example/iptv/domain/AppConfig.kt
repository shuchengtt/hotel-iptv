package com.example.iptv.domain

import java.net.URI
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PublishedConfig(
    val version: Long,
    val etag: String,
    @SerialName("server_time") val serverTime: String,
    val hotel: HotelContent? = null,
    val channels: List<Channel> = emptyList(),
    val announcements: List<Announcement> = emptyList(),
)

@Serializable
data class HotelContent(
    val name: String,
    @SerialName("welcome_message") val welcomeMessage: String,
    val description: String,
    val phone: String,
    val address: String,
    @SerialName("logo_url") val logoUrl: String? = null,
    @SerialName("gallery_urls") val galleryUrls: List<String> = emptyList(),
)

@Serializable
data class Channel(
    val id: String,
    val number: Int,
    val name: String,
    val slug: String,
    @SerialName("sort_order") val sortOrder: Int,
    @SerialName("logo_url") val logoUrl: String? = null,
    @SerialName("rtsp_url") val rtspUrl: String,
    @SerialName("hls_url") val hlsUrl: String? = null,
)

@Serializable
data class Announcement(
    val id: String,
    val title: String,
    val summary: String,
    val content: String,
    @SerialName("starts_at") val startsAt: String,
    @SerialName("ends_at") val endsAt: String,
    @SerialName("sort_order") val sortOrder: Int,
)

fun PublishedConfig.validate(): PublishedConfig {
    require(version > 0) { "配置版本无效" }
    require(etag.isNotBlank()) { "配置 ETag 为空" }
    require(serverTime.isNotBlank()) { "服务器时间为空" }
    require(channels.map { it.id }.distinct().size == channels.size) { "频道 ID 重复" }
    require(channels.map { it.number }.distinct().size == channels.size) { "频道号重复" }
    channels.forEach { channel ->
        require(channel.id.isNotBlank() && channel.name.isNotBlank()) { "频道信息不完整" }
        require(channel.number > 0) { "频道号必须大于 0" }
        val rtspOk = runCatching { URI(channel.rtspUrl).scheme.equals("rtsp", true) }.getOrDefault(false)
        val hlsOk = channel.hlsUrl?.let { runCatching { URI(it).scheme in setOf("http", "https") }.getOrDefault(false) } ?: false
        require(rtspOk || hlsOk) {
            "频道 ${channel.number} 的播放地址无效"
        }
    }
    return this
}

sealed interface ConfigState {
    data object NeedsServerAddress : ConfigState
    data object Loading : ConfigState
    data class Ready(val config: PublishedConfig, val stale: Boolean) : ConfigState
    data class Unavailable(val reason: String) : ConfigState
}

