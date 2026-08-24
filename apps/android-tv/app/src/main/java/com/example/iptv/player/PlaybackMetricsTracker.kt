package com.example.iptv.player

data class PlaybackMetrics(
    val startupMs: Long?,
    val rebufferCount: Int,
    val rebufferMs: Long,
    val droppedFrames: Int,
    val audioUnderruns: Int,
    val receivedBytes: Long,
    val bufferedDurationMs: Long,
) {
    fun toDiagnostic() = DiagnosticMetrics(
        startupMs = startupMs,
        rebufferCount = rebufferCount,
        rebufferMs = rebufferMs,
        droppedFrames = droppedFrames,
        audioUnderruns = audioUnderruns,
        receivedBytes = receivedBytes,
        bufferedDurationMs = bufferedDurationMs,
    )
}

class PlaybackMetricsTracker {
    private var startedAtMs = 0L
    private var initialReceivedBytes = -1L
    private var startupMs: Long? = null
    private var firstFrameRendered = false
    private var bufferingStartedAtMs = -1L
    private var rebufferCount = 0
    private var rebufferMs = 0L
    private var droppedFrames = 0
    private var audioUnderruns = 0

    fun start(nowMs: Long, receivedBytes: Long) {
        startedAtMs = nowMs
        initialReceivedBytes = receivedBytes
        startupMs = null
        firstFrameRendered = false
        bufferingStartedAtMs = -1L
        rebufferCount = 0
        rebufferMs = 0
        droppedFrames = 0
        audioUnderruns = 0
    }

    fun onFirstFrame(nowMs: Long) {
        if (!firstFrameRendered) {
            startupMs = (nowMs - startedAtMs).coerceAtLeast(0)
            firstFrameRendered = true
        }
    }

    fun onBuffering(nowMs: Long): Boolean {
        if (!firstFrameRendered || bufferingStartedAtMs >= 0) return false
        bufferingStartedAtMs = nowMs
        rebufferCount += 1
        return true
    }

    fun onReady(nowMs: Long): Boolean {
        if (bufferingStartedAtMs < 0) return false
        rebufferMs += (nowMs - bufferingStartedAtMs).coerceAtLeast(0)
        bufferingStartedAtMs = -1
        return true
    }

    fun addDroppedFrames(count: Int) {
        droppedFrames += count.coerceAtLeast(0)
    }

    fun onAudioUnderrun() {
        audioUnderruns += 1
    }

    fun snapshot(receivedBytes: Long, bufferedDurationMs: Long, nowMs: Long): PlaybackMetrics {
        val activeRebuffer = if (bufferingStartedAtMs >= 0) {
            (nowMs - bufferingStartedAtMs).coerceAtLeast(0)
        } else {
            0
        }
        val bytes = if (initialReceivedBytes >= 0 && receivedBytes >= initialReceivedBytes) {
            receivedBytes - initialReceivedBytes
        } else {
            0
        }
        return PlaybackMetrics(
            startupMs = startupMs,
            rebufferCount = rebufferCount,
            rebufferMs = rebufferMs + activeRebuffer,
            droppedFrames = droppedFrames,
            audioUnderruns = audioUnderruns,
            receivedBytes = bytes,
            bufferedDurationMs = bufferedDurationMs.coerceAtLeast(0),
        )
    }
}
