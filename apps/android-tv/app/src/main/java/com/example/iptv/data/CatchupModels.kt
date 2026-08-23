package com.example.iptv.data

import java.io.IOException
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class CatchupRange(
    val start: Instant,
    val end: Instant,
) {
    init {
        require(start < end) { "回看时间段必须有正时长" }
    }

    fun contains(time: Instant): Boolean = time >= start && time < end
}

enum class CatchupAvailability { AVAILABLE, EMPTY }

data class CatchupRanges(
    val channelId: String,
    val window: CatchupRange,
    val earliest: Instant?,
    val latest: Instant?,
    val ranges: List<CatchupRange>,
    val gaps: List<CatchupRange>,
    val status: CatchupAvailability,
) {
    init {
        require(channelId.isNotBlank()) { "回看频道不能为空" }
        require(ranges.zipWithNext().all { (left, right) -> left.end <= right.start }) {
            "回看时间段必须按时间排序且不能重叠"
        }
        require(gaps.all { it.start >= window.start && it.end <= window.end }) {
            "回看空档必须位于查询窗口内"
        }
        when (status) {
            CatchupAvailability.AVAILABLE -> {
                require(ranges.isNotEmpty()) { "有录像状态必须包含时间段" }
                require(earliest == ranges.first().start && latest == ranges.last().end) {
                    "回看边界与时间段不一致"
                }
            }
            CatchupAvailability.EMPTY -> require(ranges.isEmpty() && earliest == null && latest == null) {
                "无录像状态不能包含回看边界或时间段"
            }
        }
    }

    companion object {
        fun empty(channelId: String, windowStart: Instant, windowEnd: Instant) = CatchupRanges(
            channelId = channelId,
            window = CatchupRange(windowStart, windowEnd),
            earliest = null,
            latest = null,
            ranges = emptyList(),
            gaps = emptyList(),
            status = CatchupAvailability.EMPTY,
        )
    }
}

data class CatchupBlock(
    val start: Instant,
    val durationSeconds: Double,
    val url: String,
) {
    init {
        require(durationSeconds > 0.0 && durationSeconds.isFinite()) { "回看分段时长必须为正数" }
        require(url.isNotBlank()) { "回看分段地址不能为空" }
    }
}

data class CatchupManifest(
    val requestedStart: Instant,
    val actualStart: Instant,
    val latest: Instant,
    val blocks: List<CatchupBlock>,
    val nextAvailableStart: Instant?,
) {
    init {
        require(blocks.isNotEmpty()) { "回看清单必须包含分段" }
        require(blocks.zipWithNext().all { (left, right) -> left.start <= right.start }) {
            "回看分段必须按时间排序"
        }
        require(latest > actualStart) { "最新可回放时间必须晚于实际开始时间" }
        require(nextAvailableStart == null || nextAvailableStart > actualStart) {
            "下一可回放时间必须晚于当前开始时间"
        }
    }
}

data class CatchupError(
    val code: String,
    val uiMessage: String,
) {
    companion object {
        fun fromBackend(code: String): CatchupError = CatchupError(
            code = code,
            uiMessage = when (code) {
                "CHANNEL_NOT_AVAILABLE" -> "频道暂不可回看"
                "RECORDER_UNAVAILABLE" -> "录像服务暂不可用"
                "NO_RECORDING" -> "暂无可回看录像"
                "RECORDING_GAP" -> "该时间段无录像"
                "TIME_IN_FUTURE" -> "不能选择未来时间"
                "TIME_EXPIRED" -> "录像已过期"
                "INVALID_TIMESTAMP" -> "时间格式无效"
                "TERMINAL_NOT_READY" -> "终端尚未准备就绪"
                else -> "回看服务异常"
            },
        )
    }
}

class CatchupApiException(val error: CatchupError) : IOException(error.uiMessage)

class MalformedCatchupResponseException(message: String, cause: Throwable? = null) : IOException(message, cause)

@Serializable
internal data class CatchupRangesPayload(
    @SerialName("channel_id") val channelId: String,
    @SerialName("window_start") val windowStart: String,
    @SerialName("window_end") val windowEnd: String,
    val earliest: String? = null,
    val latest: String? = null,
    val ranges: List<CatchupRangePayload>,
    val gaps: List<CatchupRangePayload>,
    val status: String,
)

@Serializable
internal data class CatchupRangePayload(
    val start: String,
    val end: String,
)

@Serializable
internal data class CatchupManifestPayload(
    @SerialName("requested_start") val requestedStart: String,
    @SerialName("actual_start") val actualStart: String,
    val latest: String,
    val blocks: List<CatchupBlockPayload>,
    @SerialName("next_available_start") val nextAvailableStart: String? = null,
)

@Serializable
internal data class CatchupBlockPayload(
    val start: String,
    @SerialName("duration_seconds") val durationSeconds: Double,
    val url: String,
)

@Serializable
internal data class CatchupErrorPayload(val detail: CatchupErrorDetail? = null)

@Serializable
internal data class CatchupErrorDetail(val code: String? = null)

internal fun CatchupRangesPayload.toDomain(): CatchupRanges = CatchupRanges(
    channelId = channelId,
    window = CatchupRange(Instant.parse(windowStart), Instant.parse(windowEnd)),
    earliest = earliest?.let(Instant::parse),
    latest = latest?.let(Instant::parse),
    ranges = ranges.map { CatchupRange(Instant.parse(it.start), Instant.parse(it.end)) },
    gaps = gaps.map { CatchupRange(Instant.parse(it.start), Instant.parse(it.end)) },
    status = when (status) {
        "available" -> CatchupAvailability.AVAILABLE
        "empty" -> CatchupAvailability.EMPTY
        else -> throw IllegalArgumentException("未知回看状态")
    },
)

internal fun CatchupManifestPayload.toDomain(): CatchupManifest = CatchupManifest(
    requestedStart = Instant.parse(requestedStart),
    actualStart = Instant.parse(actualStart),
    latest = Instant.parse(latest),
    blocks = blocks.map { CatchupBlock(Instant.parse(it.start), it.durationSeconds, it.url) },
    nextAvailableStart = nextAvailableStart?.let(Instant::parse),
)
