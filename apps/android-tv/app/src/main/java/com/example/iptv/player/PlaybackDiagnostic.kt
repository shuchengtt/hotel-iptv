package com.example.iptv.player

import android.os.Build
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DiagnosticChannel(
    val id: String,
    val number: Int,
    val name: String,
)

@Serializable
data class DiagnosticDevice(
    val manufacturer: String,
    val model: String,
    val hardware: String,
    val board: String,
    @SerialName("cpu_abi") val cpuAbi: String,
    @SerialName("api_level") val apiLevel: Int,
) {
    companion object {
        fun current() = DiagnosticDevice(
            manufacturer = Build.MANUFACTURER.safeBuildValue(),
            model = Build.MODEL.safeBuildValue(),
            hardware = Build.HARDWARE.safeBuildValue(),
            board = Build.BOARD.safeBuildValue(),
            cpuAbi = runCatching { Build.SUPPORTED_ABIS?.firstOrNull() }.getOrNull().safeBuildValue(),
            apiLevel = Build.VERSION.SDK_INT,
        )
    }
}

@Serializable
data class DiagnosticVideo(
    @SerialName("decoder_name") val decoderName: String?,
    @SerialName("decoder_kind") val decoderKind: String,
    val codec: String?,
    val width: Int?,
    val height: Int?,
    @SerialName("frame_rate") val frameRate: Float?,
)

@Serializable
data class DiagnosticMetrics(
    @SerialName("startup_ms") val startupMs: Long?,
    @SerialName("rebuffer_count") val rebufferCount: Int,
    @SerialName("rebuffer_ms") val rebufferMs: Long,
    @SerialName("dropped_frames") val droppedFrames: Int,
    @SerialName("audio_underruns") val audioUnderruns: Int,
    @SerialName("received_bytes") val receivedBytes: Long,
    @SerialName("buffered_duration_ms") val bufferedDurationMs: Long,
)

@Serializable
data class PlaybackDiagnostic(
    @SerialName("session_id") val sessionId: String,
    val event: String,
    @SerialName("captured_at") val capturedAt: String,
    val channel: DiagnosticChannel,
    val device: DiagnosticDevice,
    val video: DiagnosticVideo,
    val metrics: DiagnosticMetrics,
    val protocol: String,
    @SerialName("media_path") val mediaPath: String,
    @SerialName("fallback_state") val fallbackState: String,
    val generation: Long,
    @SerialName("audio_codec") val audioCodec: String?,
    @SerialName("audio_decoder") val audioDecoder: String?,
) {
    companion object {
        fun sanitizeMediaPath(url: String): String = runCatching {
            URI(url).rawPath?.takeIf { it.startsWith('/') && it.isNotBlank() }
        }.getOrNull() ?: "/invalid"
    }
}

fun interface PlaybackDiagnosticSink {
    fun submit(diagnostic: PlaybackDiagnostic)

    companion object {
        val NONE = PlaybackDiagnosticSink { }
    }
}

class ConflatedPlaybackDiagnosticSink(
    scope: CoroutineScope,
    private val upload: suspend (PlaybackDiagnostic) -> Unit,
) : PlaybackDiagnosticSink {
    private val queue = Channel<PlaybackDiagnostic>(
        capacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    init {
        scope.launch {
            for (diagnostic in queue) {
                runCatching { upload(diagnostic) }
            }
        }
    }

    override fun submit(diagnostic: PlaybackDiagnostic) {
        queue.trySend(diagnostic)
    }
}

internal fun classifyDecoder(name: String?): String = when {
    name.isNullOrBlank() -> "unknown"
    name.contains("google", ignoreCase = true) || name.contains("ffmpeg", ignoreCase = true) -> "software"
    else -> "hardware"
}

private fun String?.safeBuildValue(): String = this?.trim().takeUnless { it.isNullOrEmpty() } ?: "unknown"
