package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailStatsFigures
import app.openhikes.core.model.TrailWidgetMetricCandidate
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.isUnderWay
import java.time.ZoneId
import java.util.Locale

/**
 * Formatted stat chip displayed in the widget header paired with its TalkBack spoken phrase.
 */
data class FormattedTrailWidgetMetric(
    val kind: TrailWidgetMetricKind,
    val value: String,
    val spokenLabel: String,
    val accessibilityPhrase: String
)

/**
 * Single formatting and TalkBack speech source of truth for home screen trail widgets.
 *
 * Delegates every number to [HikeMetricsFormatter] and [WeatherReadingFormatter] so the home screen
 * widget and in-app screens never disagree on rounding or unit conversion, and takes the words
 * around them from [TrailWidgetWords] as whole phrases.
 */
object TrailWidgetFormatter {
    fun formatMetrics(
        candidates: List<TrailWidgetMetricCandidate>,
        unit: DistanceUnit,
        words: TrailWidgetWords,
        locale: Locale = Locale.getDefault()
    ): List<FormattedTrailWidgetMetric> = candidates.map { candidate ->
        val formattedValue = when (candidate.kind) {
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.ASCENT_LEFT,
            TrailWidgetMetricKind.CURRENT_ELEVATION,
            TrailWidgetMetricKind.DESCENT,
            TrailWidgetMetricKind.HIGH_POINT,
            TrailWidgetMetricKind.LOW_POINT ->
                HikeMetricsFormatter.formatElevation(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.LENGTH,
            TrailWidgetMetricKind.DISTANCE ->
                HikeMetricsFormatter.formatDistance(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.AVERAGE_SPEED ->
                HikeMetricsFormatter.formatSpeed(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.ELAPSED -> HikeMetricsFormatter.formatElapsed(candidate.rawValue, locale)
            TrailWidgetMetricKind.POINTS -> HikeMetricsFormatter.formatCount(candidate.rawValue.toInt(), locale)
        }
        val spokenValue = when (candidate.kind) {
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.ASCENT_LEFT,
            TrailWidgetMetricKind.CURRENT_ELEVATION,
            TrailWidgetMetricKind.DESCENT,
            TrailWidgetMetricKind.HIGH_POINT,
            TrailWidgetMetricKind.LOW_POINT ->
                HikeMetricsFormatter.formatSpokenElevation(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.LENGTH,
            TrailWidgetMetricKind.DISTANCE ->
                HikeMetricsFormatter.formatSpokenDistance(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.AVERAGE_SPEED ->
                HikeMetricsFormatter.formatSpokenSpeed(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.ELAPSED -> HikeMetricsFormatter.formatSpokenElapsed(candidate.rawValue, locale)
            TrailWidgetMetricKind.POINTS -> HikeMetricsFormatter.formatCount(candidate.rawValue.toInt(), locale)
        }
        val label = words.metricLabel(candidate.kind)
        FormattedTrailWidgetMetric(
            kind = candidate.kind,
            value = formattedValue,
            spokenLabel = label,
            accessibilityPhrase = words.metricSpoken(label, spokenValue)
        )
    }

    /**
     * Spoken progress portion for a trail snapshot, deliberately `null` when idle so TalkBack
     * does not announce the trail length twice (once in status and once in the Length chip).
     */
    fun progressStatusText(
        snapshot: SharedTrailSnapshot,
        unit: DistanceUnit,
        words: TrailWidgetWords,
        locale: Locale = Locale.getDefault()
    ): String? {
        val walk = snapshot.walk
        val remaining = snapshot.remainingDistanceMeters?.let { HikeMetricsFormatter.formatDistance(it, unit, locale) }
        return if (walk != null) {
            words.walkProgress(
                percent = HikeMetricsFormatter.formatPercent(walk.coveredFraction, locale),
                isPaused = walk.state == SharedTrailSnapshot.Walk.State.PAUSED,
                remaining = remaining
            )
        } else {
            val fraction = snapshot.fractionComplete
            if (fraction != null && remaining != null) {
                words.trailProgress(HikeMetricsFormatter.formatPercent(fraction, locale), remaining)
            } else {
                null
            }
        }
    }

    fun recordingTitle(snapshot: SharedRecordingSnapshot, words: TrailWidgetWords): String =
        words.recordingTitle(snapshot.isCapturingFixes)

    fun pointCountText(pointCount: Int, words: TrailWidgetWords, locale: Locale = Locale.getDefault()): String {
        val safe = pointCount.coerceAtLeast(0)
        return words.pointCount(safe, HikeMetricsFormatter.formatCount(safe, locale))
    }

    fun temperatureNarrow(
        reading: SharedWeatherReading,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): String = WeatherReadingFormatter.formatTemperatureNarrow(reading.temperatureCelsius, unit, locale)

    fun temperatureSpoken(
        reading: SharedWeatherReading,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): String = WeatherReadingFormatter.formatTemperatureSpoken(reading.temperatureCelsius, unit, locale)

    fun trailAccessibilityDescription(
        snapshot: SharedTrailSnapshot,
        metrics: List<FormattedTrailWidgetMetric>,
        weather: SharedWeatherReading?,
        unit: DistanceUnit,
        words: TrailWidgetWords,
        locale: Locale = Locale.getDefault()
    ): String = joinSpeechParts(
        listOf(
            snapshot.title,
            progressStatusText(snapshot, unit, words, locale),
            metrics.joinToString(separator = ", ") { it.accessibilityPhrase },
            weather?.let { temperatureSpoken(it, unit, locale) }
        )
    )

    fun recordingAccessibilityDescription(
        snapshot: SharedRecordingSnapshot,
        metrics: List<FormattedTrailWidgetMetric>,
        weather: SharedWeatherReading?,
        unit: DistanceUnit,
        words: TrailWidgetWords,
        locale: Locale = Locale.getDefault()
    ): String = joinSpeechParts(
        listOf(
            recordingTitle(snapshot, words),
            if (snapshot.pointCount > 0) pointCountText(snapshot.pointCount, words, locale) else null,
            metrics.joinToString(separator = ", ") { it.accessibilityPhrase },
            weather?.let { temperatureSpoken(it, unit, locale) }
        )
    )

    /**
     * What the Trail Stats widget says about a trail at [nowEpochMillis]: a walk under way, or a
     * trail nobody is on. See [TrailStatsPresentation] for the slots.
     *
     * The time left stands still between two writes, and the arrival need not move: the widget is
     * redrawn less often than a walk publishes, so the heading can be minutes old, and the clock
     * time beside it is what stays true meanwhile. It is dropped once it is no later than
     * [nowEpochMillis], when it would be a time the hiker has already missed.
     */
    @Suppress("LongParameterList")
    fun trailStats(
        snapshot: SharedTrailSnapshot,
        nowEpochMillis: Long,
        unit: DistanceUnit,
        words: TrailWidgetWords,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): TrailStatsPresentation {
        val format = TrailStatsFormat(unit, words, locale, zoneId)
        val grid = formatMetrics(TrailStatsFigures.trailGrid(snapshot), unit, words, locale)
        return if (snapshot.isUnderWay) {
            format.underWay(snapshot, nowEpochMillis, grid)
        } else {
            format.idle(
                snapshot = snapshot,
                chips = formatMetrics(TrailStatsFigures.climbAndDescent(snapshot), unit, words, locale),
                grid = grid
            )
        }
    }

    /**
     * What the Trail Stats widget says about a recording at [nowEpochMillis]: its clock, which runs
     * through a pause as the recording screen's does, in whole minutes, and when that clock started.
     */
    @Suppress("LongParameterList")
    fun recordingStats(
        snapshot: SharedRecordingSnapshot,
        nowEpochMillis: Long,
        unit: DistanceUnit,
        words: TrailWidgetWords,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): TrailStatsPresentation {
        val format = TrailStatsFormat(unit, words, locale, zoneId)
        val clockSeconds = snapshot.clockSecondsAt(nowEpochMillis)
        val started = words.statsStarted(format.timeOfDay(snapshot.clockStartEpochMillis))
        val figures = formatMetrics(
            candidates = TrailStatsFigures.recordingGrid(snapshot),
            unit = unit,
            words = words,
            locale = locale
        )
        val distanceAndSpeed = figures.filter {
            it.kind == TrailWidgetMetricKind.DISTANCE || it.kind == TrailWidgetMetricKind.AVERAGE_SPEED
        }
        val distanceLine = format.joined(distanceAndSpeed.map { it.value })?.let { text ->
            TrailStatsPresentation.Line(
                glyph = TrailStatsPresentation.LineGlyph.DISTANCE,
                text = text,
                spoken = distanceAndSpeed.joinToString(separator = ", ") { it.accessibilityPhrase }
            )
        }
        val climbedLine = snapshot.elevationGainMeters?.takeIf { it.isFinite() && it > 0.0 }?.let { gain ->
            TrailStatsPresentation.Line(
                glyph = TrailStatsPresentation.LineGlyph.CLIMB,
                text = words.statsClimbed(format.elevation(gain)),
                spoken = words.statsClimbed(format.spokenElevation(gain))
            )
        }
        return TrailStatsPresentation(
            title = recordingTitle(snapshot, words),
            stateGlyph = if (snapshot.isCapturingFixes) {
                TrailStatsPresentation.StateGlyph.RECORDING
            } else {
                TrailStatsPresentation.StateGlyph.PAUSED
            },
            heading = HikeMetricsFormatter.formatElapsed(clockSeconds, locale),
            detail = started,
            chips = emptyList(),
            progress = null,
            lines = listOfNotNull(distanceLine, climbedLine),
            grid = figures,
            profile = null,
            isGridProminent = true,
            spokenLead = listOf(
                words.metricSpoken(
                    words.metricLabel(TrailWidgetMetricKind.ELAPSED),
                    HikeMetricsFormatter.formatSpokenElapsed(clockSeconds, locale)
                ),
                started
            )
        )
    }

    private fun joinSpeechParts(parts: List<String?>): String =
        parts.filterNotNull().filter { it.isNotBlank() }.joinToString(separator = ", ")
}
