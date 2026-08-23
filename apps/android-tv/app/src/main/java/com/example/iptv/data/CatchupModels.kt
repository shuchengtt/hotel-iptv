package com.example.iptv.data

import java.io.IOException
import java.math.BigDecimal
import java.time.Duration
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
        require(ranges.all { it.start >= window.start && it.end <= window.end }) {
            "回看时间段必须位于查询窗口内"
        }
        require(ranges.zipWithNext().all { (left, right) -> left.end <= right.start }) {
            "回看时间段必须按时间排序且不能重叠"
        }
        require(gaps.zipWithNext().all { (left, right) -> left.end <= right.start }) {
            "回看空档必须按时间排序且不能重叠"
        }
        require(gaps.all { it.start >= window.start && it.end <= window.end }) {
            "回看空档必须位于查询窗口内"
        }
        require(gaps == complementOf(ranges, window)) { "回看空档必须与可回放时间段互补" }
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

    fun isSelectableMinute(minute: Instant): Boolean {
        val selected = minute.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
        return window.contains(selected) && ranges.any { it.contains(selected) }
    }

    companion object {
        fun empty(channelId: String, windowStart: Instant, windowEnd: Instant) = CatchupRanges(
            channelId = channelId,
            window = CatchupRange(windowStart, windowEnd),
            earliest = null,
            latest = null,
            ranges = emptyList(),
            gaps = listOf(CatchupRange(windowStart, windowEnd)),
            status = CatchupAvailability.EMPTY,
        )
    }
}

data class CatchupBlock(
    val start: Instant,
    val durationSeconds: Double,
    val url: String,
) {
    val duration: Duration = preciseDuration(durationSeconds)
    val end: Instant = start.plus(duration)

    init {
        require(duration <= MAX_BLOCK_DURATION) { "回看分段时长不能超过三十分钟" }
        require(url.isNotBlank()) { "回看分段地址不能为空" }
    }

    private companion object {
        val MAX_BLOCK_DURATION: Duration = Duration.ofMinutes(30)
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
        val firstBlock = blocks.first()
        require(actualStart == firstBlock.start) {
            "回看实际开始时间必须等于首个分段起点"
        }
        require(actualStart <= requestedStart && requestedStart < firstBlock.end) {
            "首个回看分段必须覆盖请求时间"
        }
        require(blocks.zipWithNext().all { (left, right) -> left.end == right.start }) {
            "回看分段必须连续且不能跨越录像空档"
        }
        val finalEnd = blocks.last().end
        require(finalEnd <= latest) { "回看分段不能晚于最新可回放时间" }
        if (finalEnd == latest) {
            require(nextAvailableStart == null) { "到达最新可回放时间后不能提供下一时间段" }
        } else {
            require(nextAvailableStart != null && nextAvailableStart > finalEnd && nextAvailableStart < latest) {
                "下一可回放时间必须位于当前分段之后且早于最新位置"
            }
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
internal data class CatchupErrorDetail(
    val code: String? = null,
    val message: String? = null,
)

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

private fun complementOf(ranges: List<CatchupRange>, window: CatchupRange): List<CatchupRange> {
    var cursor = window.start
    val gaps = mutableListOf<CatchupRange>()
    for (range in ranges) {
        if (cursor < range.start) gaps += CatchupRange(cursor, range.start)
        cursor = range.end
    }
    if (cursor < window.end) gaps += CatchupRange(cursor, window.end)
    return gaps
}

private fun preciseDuration(seconds: Double): Duration {
    require(seconds.isFinite() && seconds > 0.0) { "回看分段时长必须为正数" }
    return try {
        Duration.ofNanos(
            BigDecimal.valueOf(seconds)
                .movePointRight(9)
                .longValueExact(),
        )
    } catch (error: ArithmeticException) {
        throw IllegalArgumentException("回看分段时长必须精确到纳秒", error)
    }
}
