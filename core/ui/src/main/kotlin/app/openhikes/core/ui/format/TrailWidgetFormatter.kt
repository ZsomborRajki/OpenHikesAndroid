package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWidgetMetricCandidate
import app.openhikes.core.model.TrailWidgetMetricKind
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
            TrailWidgetMetricKind.CURRENT_ELEVATION ->
                HikeMetricsFormatter.formatElevation(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.LENGTH,
            TrailWidgetMetricKind.DISTANCE ->
                HikeMetricsFormatter.formatDistance(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.AVERAGE_SPEED ->
                HikeMetricsFormatter.formatSpeed(candidate.rawValue, unit, locale)
        }
        val spokenValue = when (candidate.kind) {
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.CURRENT_ELEVATION ->
                HikeMetricsFormatter.formatSpokenElevation(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.LENGTH,
            TrailWidgetMetricKind.DISTANCE ->
                HikeMetricsFormatter.formatSpokenDistance(candidate.rawValue, unit, locale)
            TrailWidgetMetricKind.AVERAGE_SPEED ->
                HikeMetricsFormatter.formatSpokenSpeed(candidate.rawValue, unit, locale)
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

    private fun joinSpeechParts(parts: List<String?>): String =
        parts.filterNotNull().filter { it.isNotBlank() }.joinToString(separator = ", ")
}
