package com.example.iptv.player

object VodResumePolicy {
    private const val COMPLETION_WINDOW_MS = 120_000L

    fun startPosition(positionMs: Long, durationMs: Long): Long {
        if (positionMs <= 0 || durationMs <= 0) return 0L
        val clamped = positionMs.coerceAtMost(durationMs)
        return if (durationMs - clamped < COMPLETION_WINDOW_MS) 0L else clamped
    }
}
