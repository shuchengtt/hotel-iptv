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
    val vod: List<VodTitle> = emptyList(),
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
    @SerialName("preferred_protocol") val preferredProtocol: String = "hls",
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

@Serializable
data class VodTitle(
    val id: String,
    val title: String,
    val category: String,
    @SerialName("cover_url") val coverUrl: String? = null,
    val introduction: String,
    @SerialName("sort_order") val sortOrder: Int,
    val episodes: List<VodEpisode>,
)

@Serializable
data class VodEpisode(
    val id: String,
    @SerialName("episode_number") val episodeNumber: Int,
    val name: String,
    @SerialName("media_url") val mediaUrl: String,
    @SerialName("duration_ms") val durationMs: Long,
    val width: Int,
    val height: Int,
    @SerialName("video_codec") val videoCodec: String,
    @SerialName("audio_codec") val audioCodec: String,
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
        require(channel.preferredProtocol in setOf("hls", "rtsp")) {
            "频道 ${channel.number} 的首选播放协议无效"
        }
        require(rtspOk || hlsOk) {
            "频道 ${channel.number} 的播放地址无效"
        }
    }
    val categories = setOf("movie", "tv_series", "variety", "animation", "short_drama")
    require(vod.map { it.id }.distinct().size == vod.size) { "点播节目 ID 重复" }
    val episodes = vod.flatMap(VodTitle::episodes)
    require(episodes.map { it.id }.distinct().size == episodes.size) { "点播分集 ID 重复" }
    vod.forEach { title ->
        require(title.id.isNotBlank() && title.title.isNotBlank()) { "点播节目信息不完整" }
        require(title.category in categories) { "点播节目分类无效" }
        require(title.episodes.isNotEmpty()) { "点播节目必须包含分集" }
        title.coverUrl?.let { requireHttpUrl(it, "点播封面地址无效") }
        title.episodes.forEach { episode ->
            require(episode.id.isNotBlank() && episode.name.isNotBlank()) { "点播分集信息不完整" }
            require(episode.episodeNumber > 0) { "点播集数必须大于 0" }
            require(episode.durationMs > 0 && episode.width > 0 && episode.height > 0) { "点播媒体信息无效" }
            require(episode.videoCodec == "h264" && episode.audioCodec == "aac") { "点播媒体编码不兼容" }
            requireHttpUrl(episode.mediaUrl, "点播媒体地址无效")
        }
    }
    return this
}

private fun requireHttpUrl(value: String, message: String) {
    val valid = runCatching {
        val uri = URI(value)
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
    require(valid) { message }
}

sealed interface ConfigState {
    data object NeedsServerAddress : ConfigState
    data object Loading : ConfigState
    data class Ready(val config: PublishedConfig, val stale: Boolean) : ConfigState
    data class Unavailable(val reason: String) : ConfigState
}

