package com.example.iptv

import android.app.Application
import com.example.iptv.data.ConfigDatabase
import com.example.iptv.data.ConfigSocket
import com.example.iptv.data.DefaultCatchupRepository
import com.example.iptv.data.DefaultConfigRepository
import com.example.iptv.data.DefaultWeatherRepository
import com.example.iptv.data.HttpTerminalApi
import com.example.iptv.data.RegistrationCoordinator
import com.example.iptv.data.RoomConfigCache
import com.example.iptv.data.SettingsStore
import com.example.iptv.data.VodResumeStore
import com.example.iptv.player.ConflatedPlaybackDiagnosticSink
import com.example.iptv.player.PlaybackDiagnosticSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

class IptvApplication : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var registration: RegistrationCoordinator
        private set
    lateinit var repository: DefaultConfigRepository
        private set
    lateinit var weatherRepository: DefaultWeatherRepository
        private set
    lateinit var catchupRepository: DefaultCatchupRepository
        private set
    lateinit var vodResumeStore: VodResumeStore
        private set
    lateinit var playbackDiagnostics: PlaybackDiagnosticSink
        private set

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val client = OkHttpClient()
        settings = SettingsStore(this)
        vodResumeStore = VodResumeStore(this)
        val api = HttpTerminalApi(client)
        playbackDiagnostics = ConflatedPlaybackDiagnosticSink(applicationScope) { diagnostic ->
            val serverUrl = settings.serverUrl.first() ?: return@ConflatedPlaybackDiagnosticSink
            val credentials = settings.credentials.first() ?: return@ConflatedPlaybackDiagnosticSink
            api.reportPlaybackDiagnostic(serverUrl, credentials, diagnostic)
        }
        registration = RegistrationCoordinator(settings, api, BuildConfig.VERSION_NAME)
        repository = DefaultConfigRepository(
            settings = settings,
            cache = RoomConfigCache(ConfigDatabase.get(this)),
            gateway = api,
            events = ConfigSocket(client),
            androidVersion = android.os.Build.VERSION.RELEASE,
            appVersion = BuildConfig.VERSION_NAME,
        )
        weatherRepository = DefaultWeatherRepository(settings, api)
        catchupRepository = DefaultCatchupRepository(settings, api)
    }
}
