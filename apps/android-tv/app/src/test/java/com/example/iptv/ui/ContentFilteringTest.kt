package com.example.iptv.ui

import com.example.iptv.domain.Announcement
import com.example.iptv.domain.PublishedConfig
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class ContentFilteringTest {
    @Test
    fun `only announcements inside half open publication window are visible`() {
        val now = Instant.parse("2026-08-13T12:00:00Z")
        val config = config(
            announcement("active-old", "2026-08-12T00:00:00Z", "2026-08-14T00:00:00Z"),
            announcement("future", "2026-08-14T00:00:00Z", "2026-08-15T00:00:00Z"),
            announcement("ended", "2026-08-10T00:00:00Z", "2026-08-13T12:00:00Z"),
            announcement("active-new", "2026-08-13T11:00:00Z", "2026-08-13T13:00:00Z"),
            announcement("invalid", "not-a-date", "2026-08-14T00:00:00Z"),
        )

        assertEquals(listOf("active-new", "active-old"), activeAnnouncements(config, now).map { it.id })
    }

    private fun config(vararg announcements: Announcement) = PublishedConfig(
        version = 1,
        etag = "v1",
        serverTime = "2026-08-13T12:00:00Z",
        announcements = announcements.toList(),
    )

    private fun announcement(id: String, start: String, end: String) = Announcement(
        id = id,
        title = id,
        summary = "",
        content = "",
        startsAt = start,
        endsAt = end,
        sortOrder = 0,
    )
}
