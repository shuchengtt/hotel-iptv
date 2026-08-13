package com.example.iptv.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.iptvSettings by preferencesDataStore(name = "iptv_settings")

interface TerminalSettings {
    val serverUrl: Flow<String?>
    val credentials: Flow<TerminalCredentials?>
}

class SettingsStore(private val context: Context) : TerminalSettings {
    override val serverUrl: Flow<String?> = context.iptvSettings.data.map { it[SERVER_URL] }
    val installationId: Flow<String?> = context.iptvSettings.data.map { it[INSTALLATION_ID] }
    override val credentials: Flow<TerminalCredentials?> = context.iptvSettings.data.map { values ->
        val deviceId = values[DEVICE_ID]
        val token = values[TOKEN]
        if (deviceId != null && token != null) TerminalCredentials(deviceId, token) else null
    }

    suspend fun saveServerUrl(url: String) {
        context.iptvSettings.edit { it[SERVER_URL] = ServerAddress.normalize(url) }
    }

    suspend fun ensureInstallationId(): String {
        installationId.first()?.let { return it }
        val generated = UUID.randomUUID().toString()
        context.iptvSettings.edit { values ->
            if (values[INSTALLATION_ID] == null) values[INSTALLATION_ID] = generated
        }
        return installationId.first() ?: generated
    }

    suspend fun saveCredentials(value: TerminalCredentials) {
        context.iptvSettings.edit {
            it[DEVICE_ID] = value.deviceId
            it[TOKEN] = value.token
        }
    }

    suspend fun clearServerAndCredentials() {
        context.iptvSettings.edit {
            it.remove(SERVER_URL)
            it.remove(DEVICE_ID)
            it.remove(TOKEN)
        }
    }

    companion object {
        const val EMULATOR_DEFAULT_URL = "http://10.0.2.2:8080"
        private val SERVER_URL = stringPreferencesKey("server_url")
        private val INSTALLATION_ID = stringPreferencesKey("installation_id")
        private val DEVICE_ID = stringPreferencesKey("device_id")
        private val TOKEN = stringPreferencesKey("terminal_token")
    }
}
