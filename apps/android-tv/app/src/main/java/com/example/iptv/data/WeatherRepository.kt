package com.example.iptv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface WeatherState {
    data object Loading : WeatherState
    data object Unavailable : WeatherState
    data class Ready(
        val city: String,
        val condition: String,
        val temperatureC: Double,
        val observedAt: String?,
        val stale: Boolean,
    ) : WeatherState
}

interface WeatherGateway {
    suspend fun fetchWeather(
        serverUrl: String,
        credentials: TerminalCredentials,
    ): WeatherResponse
}

private data class WeatherSource(
    val serverUrl: String,
    val credentials: TerminalCredentials,
)

class DefaultWeatherRepository(
    private val settings: TerminalSettings,
    private val gateway: WeatherGateway,
) {
    private val mutableState = MutableStateFlow<WeatherState>(WeatherState.Loading)
    val state: StateFlow<WeatherState> = mutableState.asStateFlow()
    private var refreshJob: Job? = null
    private var activeSource: WeatherSource? = null

    suspend fun refresh() {
        val serverUrl = settings.serverUrl.first()
        val credentials = settings.credentials.first()
        if (serverUrl == null || credentials == null) {
            activeSource = null
            mutableState.value = WeatherState.Unavailable
            return
        }
        val source = WeatherSource(serverUrl, credentials)
        if (activeSource != source) {
            activeSource = source
            mutableState.value = WeatherState.Loading
        }
        try {
            val response = gateway.fetchWeather(serverUrl, credentials)
            if (activeSource != source) return
            if (!response.available) {
                markUnavailable()
                return
            }
            val city = response.city
            val condition = response.condition
            val temperatureC = response.temperatureC
            if (city == null || condition == null || temperatureC == null) {
                markUnavailable()
                return
            }
            mutableState.value = WeatherState.Ready(
                city = city,
                condition = condition,
                temperatureC = temperatureC,
                observedAt = response.observedAt,
                stale = response.stale,
            )
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (activeSource == source) markUnavailable()
        }
    }

    fun start(scope: CoroutineScope) {
        stop()
        refreshJob = scope.launch {
            refresh()
            while (isActive) {
                delay(REFRESH_INTERVAL_MILLIS)
                refresh()
            }
        }
    }

    fun stop() {
        refreshJob?.cancel()
        refreshJob = null
    }

    fun reset() {
        activeSource = null
        mutableState.value = WeatherState.Loading
    }

    private fun markUnavailable() {
        val previous = mutableState.value as? WeatherState.Ready
        mutableState.value = previous?.copy(stale = true) ?: WeatherState.Unavailable
    }

    private companion object {
        const val REFRESH_INTERVAL_MILLIS = 10 * 60 * 1_000L
    }
}
