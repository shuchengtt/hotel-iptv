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

    override fun onCreate() {
        super.onCreate()
        val client = OkHttpClient()
        settings = SettingsStore(this)
        vodResumeStore = VodResumeStore(this)
        val api = HttpTerminalApi(client)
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
