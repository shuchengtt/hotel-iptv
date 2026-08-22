package com.example.iptv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodResumeStoreTest {
    @Test
    fun `stores positions prunes IDs and keeps only 200 recent entries`() {
        var now = 1L
        val preferences = FakeVodResumePreferences()
        val store = VodResumeStore(preferences) { now++ }

        repeat(205) { store.save("episode-$it", it * 1_000L) }
        assertNull(store.positionFor("episode-0"))
        assertEquals(204_000L, store.positionFor("episode-204"))

        store.prune(setOf("episode-203", "episode-204"))
        assertEquals(2, store.entries().size)
        assertTrue(preferences.asyncWrites > 0)
    }

    @Test
    fun `commit persists synchronously and remove clears an entry`() {
        val preferences = FakeVodResumePreferences()
        val store = VodResumeStore(preferences) { 1L }
        store.commit("episode-1", 90_000L)
        assertEquals(90_000L, store.positionFor("episode-1"))
        assertEquals(1, preferences.syncWrites)
        store.remove("episode-1")
        assertNull(store.positionFor("episode-1"))
    }
}

private class FakeVodResumePreferences : VodResumePreferences {
    private var value: String? = null
    var asyncWrites = 0
    var syncWrites = 0
    override fun read(): String? = value
    override fun write(value: String, synchronous: Boolean): Boolean {
        this.value = value
        if (synchronous) syncWrites++ else asyncWrites++
        return true
    }
}
