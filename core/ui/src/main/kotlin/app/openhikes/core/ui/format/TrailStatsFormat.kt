package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailStatsFigures
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.WalkTimeLeft
import app.openhikes.core.model.arrivalEpochMillis
import app.openhikes.core.model.isWalkLiveAt
import app.openhikes.core.model.statsProfile
import app.openhikes.core.model.widgetPosition
import java.time.ZoneId
import java.util.Locale

/**
 * The unit, words, locale and zone one [TrailStatsPresentation] is made in, and the trail's slots
 * [TrailWidgetFormatter.trailStats] fills with them.
 */
internal class TrailStatsFormat(
    private val unit: DistanceUnit,
    val words: TrailWidgetWords,
    private val locale: Locale,
    private val zoneId: ZoneId,
    private val is24Hour: Boolean? = null
) {
    fun distance(meters: Double): String = HikeMetricsFormatter.formatDistance(meters, unit, locale)

    fun spokenDistance(meters: Double): String = HikeMetricsFormatter.formatSpokenDistance(meters, unit, locale)

    fun elevation(meters: Double): String = HikeMetricsFormatter.formatElevation(meters, unit, locale)

    fun spokenElevation(meters: Double): String = HikeMetricsFormatter.formatSpokenElevation(meters, unit, locale)

    fun timeOfDay(epochMillis: Long): String =
        HikeMetricsFormatter.formatTimeOfDay(epochMillis, locale, zoneId, is24Hour)

    /** The parts there are, with a dot between them, or `null` for none. */
    fun joined(parts: List<String?>): String? = parts.filterNotNull().reduceOrNull(words::statsJoined)

    /** A trail nobody is on: its length, its climb and descent, and the heights it runs between. */
    fun idle(
        snapshot: SharedTrailSnapshot,
        chips: List<FormattedTrailWidgetMetric>,
        grid: List<FormattedTrailWidgetMetric>
    ): TrailStatsPresentation = TrailStatsPresentation(
        title = snapshot.title,
        stateGlyph = null,
        heading = distance(snapshot.totalDistanceMeters),
        detail = null,
        chips = chips,
        progress = null,
        lines = listOfNotNull(heightsLine(snapshot)),
        grid = grid,
        profile = snapshot.statsProfile,
        isGridProminent = false,
        spokenLead = listOf(words.statsLength(spokenDistance(snapshot.totalDistanceMeters)))
    )

    /** A walk under way, or a trail followed without one. */
    fun underWay(
        snapshot: SharedTrailSnapshot,
        nowEpochMillis: Long,
        grid: List<FormattedTrailWidgetMetric>
    ): TrailStatsPresentation {
        val walk = snapshot.walk
        val isPaused = walk?.state == SharedTrailSnapshot.Walk.State.PAUSED
        val way = wayAhead(snapshot, nowEpochMillis)
        val progress = snapshot.progressFraction?.let { fraction ->
            TrailStatsPresentation.Progress(
                fraction = fraction,
                percent = HikeMetricsFormatter.formatPercent(fraction, locale)
            )
        }
        val spokenProgress = progress?.let {
            val whole = HikeMetricsFormatter.formatCount(HikeMetricsFormatter.wholePercent(it.fraction), locale)
            words.statsPercent(whole, isWalking = walk != null)
        }
        return TrailStatsPresentation(
            title = snapshot.title,
            stateGlyph = if (isPaused) TrailStatsPresentation.StateGlyph.PAUSED else null,
            heading = way.heading,
            detail = way.detail,
            chips = emptyList(),
            progress = progress,
            lines = listOfNotNull(climbAheadLine(snapshot), heightsLine(snapshot)),
            grid = grid,
            profile = snapshot.statsProfile,
            isGridProminent = false,
            spokenLead = listOfNotNull(words.statsPaused().takeIf { isPaused }, way.spokenHeading) +
                way.spokenDetail +
                listOfNotNull(spokenProgress, snapshot.widgetPosition?.direction?.let(words::walkDirection))
        )
    }

    /** What the heading and the line under it say about the way still ahead, written and spoken. */
    private class WayAhead(
        val heading: String,
        val spokenHeading: String,
        val detail: String,
        val spokenDetail: List<String>
    )

    // Only an active walk has a deadline. A paused walk keeps its frozen estimate.
    private fun SharedTrailSnapshot.Walk.currentEstimate(isLive: Boolean, deadline: Long?): Double? {
        if (state == SharedTrailSnapshot.Walk.State.ACTIVE && deadline == null) return null
        return secondsLeft?.takeIf { isLive && it.isFinite() && it > 0.0 }
    }

    /**
     * The heading is the time left, or the distance left without an estimate, or the route's length
     * before a fix places the hiker. The distance stands under a time, beside the arrival, and the
     * length stands there when neither does.
     */
    private fun wayAhead(snapshot: SharedTrailSnapshot, nowEpochMillis: Long): WayAhead {
        val walk = snapshot.walk
        val remainingMeters = walk?.metersLeft?.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
            ?: snapshot.remainingDistanceMeters
        // A walk no longer live keeps where it got to, but not what runs on with the clock.
        val isLive = snapshot.isWalkLiveAt(nowEpochMillis)
        val deadline = snapshot.arrivalEpochMillis?.takeIf { isLive && it > nowEpochMillis }
        val secondsLeft = walk?.currentEstimate(isLive, deadline)
        val length = distance(snapshot.totalDistanceMeters)
        val spokenLength = spokenDistance(snapshot.totalDistanceMeters)
        val remaining = remainingMeters?.let(::distance)
        val spokenRemaining = remainingMeters?.let(::spokenDistance)
        val timeLeft = secondsLeft?.let { HikeMetricsFormatter.formatWalkTimeLeft(it, locale) }
        val spokenTimeLeft = secondsLeft?.let {
            HikeMetricsFormatter.formatSpokenDuration(WalkTimeLeft.minutesLeft(it) * SECONDS_PER_MINUTE, locale)
        }
        val arrival = deadline?.let { words.statsArrival(timeOfDay(it)) }
        val isFinished = walk?.state == SharedTrailSnapshot.Walk.State.FINISHED
        val left = (timeLeft ?: remaining)?.let(words::statsLeft)
        val spokenLeft = (spokenTimeLeft ?: spokenRemaining)?.let(words::statsLeft)
        val heading = if (isFinished) words.statsFinished() else left ?: length
        return WayAhead(
            heading = heading,
            spokenHeading = if (isFinished) heading else spokenLeft ?: spokenLength,
            detail = joined(listOf(remaining.takeIf { timeLeft != null }, arrival)) ?: words.statsLength(length),
            spokenDetail = listOfNotNull(spokenRemaining.takeIf { timeLeft != null }, arrival)
                .ifEmpty { listOf(words.statsLength(spokenLength)) }
        )
    }

    /**
     * What is still to climb, or the route's whole climb where the walk cannot say: a follow with
     * no heights on the way ahead has none to measure. A walk that measured the way ahead and found
     * no climb on it has no line at all: the route's whole climb here would read as what is left.
     */
    private fun climbAheadLine(snapshot: SharedTrailSnapshot): TrailStatsPresentation.Line? {
        val left = snapshot.walk?.ascentLeftMeters
        return if (left != null) {
            TrailStatsFigures.ascentLeftCandidate(left)?.let { ahead ->
                TrailStatsPresentation.Line(
                    glyph = TrailStatsPresentation.LineGlyph.CLIMB,
                    text = words.statsAscentLeft(elevation(ahead.rawValue)),
                    spoken = words.statsAscentLeft(spokenElevation(ahead.rawValue))
                )
            }
        } else {
            snapshot.elevationGainMeters?.takeIf { it.isFinite() && it > 0.0 }?.let { gain ->
                val label = words.metricLabel(TrailWidgetMetricKind.ASCENT)
                TrailStatsPresentation.Line(
                    glyph = TrailStatsPresentation.LineGlyph.CLIMB,
                    text = words.metricSpoken(label, elevation(gain)),
                    spoken = words.metricSpoken(label, spokenElevation(gain))
                )
            }
        }
    }

    /**
     * The height the hiker is at and the highest the trail reaches, or the two heights the trail
     * runs between where no fix says the first. Each is one sentence, not two halves joined here,
     * because a translation orders the words of a line as a whole.
     *
     * No line where the route has no heights, or heights that stand for none
     * ([SharedTrailSnapshot.hasPlaceholderHeights]): "Lowest 0 m · top 0 m" would be a figure the
     * widget does not have.
     */
    private fun heightsLine(snapshot: SharedTrailSnapshot): TrailStatsPresentation.Line? {
        val high = snapshot.elevationHighMeters?.takeIf { it.isFinite() && !snapshot.hasPlaceholderHeights }
            ?: return null
        val now = snapshot.liveFix?.elevationMeters?.takeIf { it.isFinite() }
        val low = snapshot.elevationLowMeters?.takeIf { it.isFinite() }
        return when {
            now != null -> heightsLine(words::statsHeightsNow, now, high)
            low != null -> heightsLine(words::statsHeights, low, high)
            else -> null
        }
    }

    private fun heightsLine(phrase: (String, String) -> String, first: Double, high: Double) =
        TrailStatsPresentation.Line(
            glyph = TrailStatsPresentation.LineGlyph.HEIGHTS,
            text = phrase(elevation(first), elevation(high)),
            spoken = phrase(spokenElevation(first), spokenElevation(high))
        )

    private companion object {
        const val SECONDS_PER_MINUTE = 60.0
    }
}
