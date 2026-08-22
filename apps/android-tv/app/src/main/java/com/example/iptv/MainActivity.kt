package com.example.iptv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.iptv.data.RetryableConnectionException
import com.example.iptv.domain.ConfigState
import com.example.iptv.ui.IptvApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            IptvApp(
                session = model.session,
                credentials = model.iptvApplication.settings.credentials,
                configState = model.iptvApplication.repository.state,
                weatherState = model.iptvApplication.weatherRepository.state,
                vodResumeStore = model.iptvApplication.vodResumeStore,
                onConnect = model::connect,
                onRefresh = model::refresh,
                onChangeServer = model::changeServer,
            )
        }
    }
}

data class SessionState(
    val needsSetup: Boolean = false,
    val connecting: Boolean = false,
    val setupError: String? = null,
)

class MainViewModel(application: android.app.Application) : AndroidViewModel(application) {
    val iptvApplication: IptvApplication = application as IptvApplication
    private val mutableSession = MutableStateFlow(SessionState())
    val session: StateFlow<SessionState> = mutableSession.asStateFlow()

    init {
        viewModelScope.launch {
            val url = iptvApplication.settings.serverUrl.first()
            if (url == null) {
                mutableSession.value = SessionState(needsSetup = true)
            } else {
                connect(url)
            }
        }
    }

    fun connect(url: String) {
        if (mutableSession.value.connecting) return
        viewModelScope.launch {
            mutableSession.value = SessionState(needsSetup = true, connecting = true)
            try {
                iptvApplication.registration.register(url)
                mutableSession.value = SessionState(needsSetup = false)
                iptvApplication.repository.start(viewModelScope)
                iptvApplication.weatherRepository.start(viewModelScope)
            } catch (error: Exception) {
                mutableSession.value = SessionState(
                    needsSetup = true,
                    setupError = error.message ?: if (error is RetryableConnectionException) {
                        "暂时无法连接服务器"
                    } else {
                        "服务器配置失败"
                    },
                )
            }
        }
    }

    fun refresh() {
        viewModelScope.launch { iptvApplication.repository.refresh() }
    }

    fun changeServer() {
        iptvApplication.weatherRepository.stop()
        iptvApplication.weatherRepository.reset()
        viewModelScope.launch {
            iptvApplication.repository.stop()
            iptvApplication.settings.clearServerAndCredentials()
            mutableSession.value = SessionState(needsSetup = true)
        }
    }

    override fun onCleared() {
        iptvApplication.repository.stop()
        iptvApplication.weatherRepository.stop()
        super.onCleared()
    }
}
