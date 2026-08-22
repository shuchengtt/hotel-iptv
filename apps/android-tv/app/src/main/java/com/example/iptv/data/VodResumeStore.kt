package com.example.iptv.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface VodResumePreferences {
    fun read(): String?
    fun write(value: String, synchronous: Boolean): Boolean
}

interface VodResumeStorage {
    fun positionFor(episodeId: String): Long?
    fun save(episodeId: String, positionMs: Long)
    fun commit(episodeId: String, positionMs: Long): Boolean
    fun remove(episodeId: String)
    fun prune(validEpisodeIds: Set<String>)
}

private class AndroidVodResumePreferences(
    private val preferences: SharedPreferences,
) : VodResumePreferences {
    override fun read(): String? = preferences.getString(KEY, null)

    override fun write(value: String, synchronous: Boolean): Boolean {
        val editor = preferences.edit().putString(KEY, value)
        if (synchronous) return editor.commit()
        editor.apply()
        return true
    }

    private companion object { const val KEY = "entries" }
}

@Serializable
private data class ResumeEntry(val positionMs: Long, val updatedAt: Long)

class VodResumeStore(
    private val preferences: VodResumePreferences,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val clock: () -> Long = System::currentTimeMillis,
) : VodResumeStorage {
    constructor(context: Context) : this(
        AndroidVodResumePreferences(context.getSharedPreferences("vod_resume", Context.MODE_PRIVATE)),
    )

    private var values: MutableMap<String, ResumeEntry> = decode(preferences.read())

    override fun positionFor(episodeId: String): Long? = values[episodeId]?.positionMs

    override fun save(episodeId: String, positionMs: Long) {
        update(episodeId, positionMs, synchronous = false)
    }

    override fun commit(episodeId: String, positionMs: Long): Boolean =
        update(episodeId, positionMs, synchronous = true)

    override fun remove(episodeId: String) {
        if (values.remove(episodeId) != null) persist(synchronous = false)
    }

    override fun prune(validEpisodeIds: Set<String>) {
        values.keys.retainAll(validEpisodeIds)
        persist(synchronous = false)
    }

    fun entries(): Map<String, Long> = values.mapValues { it.value.positionMs }

    private fun update(episodeId: String, positionMs: Long, synchronous: Boolean): Boolean {
        require(episodeId.isNotBlank())
        if (positionMs <= 0) values.remove(episodeId)
        else values[episodeId] = ResumeEntry(positionMs, clock())
        trim()
        return persist(synchronous)
    }

    private fun trim() {
        if (values.size <= MAX_ENTRIES) return
        values = values.entries
            .sortedByDescending { it.value.updatedAt }
            .take(MAX_ENTRIES)
            .associateTo(linkedMapOf()) { it.key to it.value }
    }

    private fun persist(synchronous: Boolean): Boolean =
        preferences.write(json.encodeToString(values), synchronous)

    private fun decode(raw: String?): MutableMap<String, ResumeEntry> {
        if (raw.isNullOrBlank()) return linkedMapOf()
        return runCatching {
            json.decodeFromString<Map<String, ResumeEntry>>(raw).toMutableMap()
        }.getOrDefault(linkedMapOf())
    }

    private companion object { const val MAX_ENTRIES = 200 }
}
