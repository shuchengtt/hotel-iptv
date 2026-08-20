package com.example.iptv.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class RegisterRequest(
    @SerialName("installation_id") val installationId: String,
    @SerialName("app_version") val appVersion: String,
)

@Serializable
data class RegisterResponse(
    @SerialName("device_id") val deviceId: String,
    val token: String? = null,
    @SerialName("already_registered") val alreadyRegistered: Boolean,
)

@Serializable
data class HeartbeatRequest(
    @SerialName("android_version") val androidVersion: String,
    @SerialName("app_version") val appVersion: String,
    @SerialName("current_channel_id") val currentChannelId: String? = null,
    @SerialName("configuration_version") val configurationVersion: Long? = null,
)

@Serializable
data class WeatherResponse(
    val available: Boolean,
    val city: String? = null,
    @SerialName("weatherText") val condition: String? = null,
    val temperatureC: Double? = null,
    val observedAt: String? = null,
    val stale: Boolean = false,
)

data class TerminalCredentials(
    val deviceId: String,
    val token: String,
)

data class RegistrationResult(
    val deviceId: String,
    val token: String?,
    val alreadyRegistered: Boolean,
)

