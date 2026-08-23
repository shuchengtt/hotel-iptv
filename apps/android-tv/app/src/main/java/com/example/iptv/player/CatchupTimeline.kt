package com.example.iptv.player

import com.example.iptv.data.CatchupBlock
import com.example.iptv.data.CatchupManifest
import com.example.iptv.data.CatchupRange
import com.example.iptv.data.CatchupRanges
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

sealed interface CatchupSeekResult {
    data class Position(val time: Instant) : CatchupSeekResult
    data class Gap(val nextAvailableStart: Instant?) : CatchupSeekResult
    data class Latest(val time: Instant) : CatchupSeekResult
}

sealed interface CatchupBlockTransition {
    data class Next(val block: CatchupBlock) : CatchupBlockTransition
    data class Gap(val nextAvailableStart: Instant?) : CatchupBlockTransition
    data class Latest(val time: Instant) : CatchupBlockTransition
}

object CatchupTimeline {
    private val shanghai = ZoneId.of("Asia/Shanghai")

    fun twelveHourBounds(end: Instant): CatchupRange = CatchupRange(end.minus(Duration.ofHours(12)), end)

    fun dayLabel(time: Instant, reference: Instant): String = when (
        time.atZone(shanghai).toLocalDate().toEpochDay() - reference.atZone(shanghai).toLocalDate().toEpochDay()
    ) {
        0L -> "今天"
        -1L -> "昨天"
        else -> time.atZone(shanghai).toLocalDate().toString()
    }

    fun isMinuteAvailable(minute: Instant, ranges: List<CatchupRange>): Boolean =
        ranges.any { it.contains(minute.truncatedTo(ChronoUnit.MINUTES)) }

    fun isMinuteAvailable(minute: Instant, availability: CatchupRanges): Boolean =
        availability.isSelectableMinute(minute)

    fun initialMinute(ranges: List<CatchupRange>): Instant? = ranges.lastOrNull()
        ?.end
        ?.minusNanos(1)
        ?.truncatedTo(ChronoUnit.MINUTES)

    fun initialPlaybackStart(manifest: CatchupManifest): Instant = manifest.actualStart

    fun seek(position: Instant, seconds: Long, ranges: List<CatchupRange>): CatchupSeekResult {
        val currentIndex = ranges.indexOfFirst { it.contains(position) }
        if (currentIndex == -1) return CatchupSeekResult.Gap(ranges.firstOrNull { it.start > position }?.start)
        val current = ranges[currentIndex]
        val target = position.plusSeconds(seconds)
        if (target < current.start) return CatchupSeekResult.Position(current.start)
        if (target < current.end) return CatchupSeekResult.Position(target)
        val next = ranges.getOrNull(currentIndex + 1)
        return when {
            next != null && target >= next.start -> CatchupSeekResult.Gap(next.start)
            next != null -> CatchupSeekResult.Gap(next.start)
            else -> CatchupSeekResult.Latest(current.end)
        }
    }

    fun onBlockEnded(
        blockIndex: Int,
        blocks: List<CatchupBlock>,
        latest: Instant,
        nextAvailableStart: Instant?,
    ): CatchupBlockTransition {
        val next = blocks.getOrNull(blockIndex + 1)
        if (next != null) return CatchupBlockTransition.Next(next)
        return if (blocks.getOrNull(blockIndex)?.end == latest) {
            CatchupBlockTransition.Latest(latest)
        } else {
            CatchupBlockTransition.Gap(nextAvailableStart)
        }
    }

    fun preserveChannelTime(position: Instant, targetRanges: List<CatchupRange>): Instant? =
        position.takeIf { time -> targetRanges.any { it.contains(time) } }
}
