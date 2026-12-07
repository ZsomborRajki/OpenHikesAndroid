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
 * widget and in-app screens never disagree on rounding or unit conversion.
 */
object TrailWidgetFormatter {
    fun formatMetrics(
        candidates: List<TrailWidgetMetricCandidate>,
        unit: DistanceUnit,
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
        val label = spokenLabel(candidate.kind)
        FormattedTrailWidgetMetric(
            kind = candidate.kind,
            value = formattedValue,
            spokenLabel = label,
            accessibilityPhrase = "$label $spokenValue"
        )
    }

    /**
     * Spoken progress portion for a trail snapshot, deliberately `null` when idle so TalkBack
     * does not announce the trail length twice (once in status and once in the Length chip).
     */
    fun progressStatusText(
        snapshot: SharedTrailSnapshot,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): String? {
        val walk = snapshot.walk
        return if (walk != null) {
            val percent = HikeMetricsFormatter.formatPercent(walk.coveredFraction, locale)
            val prefix = if (walk.state == SharedTrailSnapshot.Walk.State.PAUSED) "Paused · " else ""
            val covered = "$prefix$percent hiked"
            val remaining = snapshot.remainingDistanceMeters
            if (remaining != null) {
                "$covered · ${HikeMetricsFormatter.formatDistance(remaining, unit, locale)} left"
            } else {
                covered
            }
        } else {
            val fraction = snapshot.fractionComplete
            val remaining = snapshot.remainingDistanceMeters
            if (fraction != null && remaining != null) {
                val percent = HikeMetricsFormatter.formatPercent(fraction, locale)
                "$percent · ${HikeMetricsFormatter.formatDistance(remaining, unit, locale)} left"
            } else {
                null
            }
        }
    }

    fun recordingTitle(snapshot: SharedRecordingSnapshot): String =
        if (snapshot.isCapturingFixes) "Recording Hike" else "Recording Paused"

    fun pointCountText(pointCount: Int, locale: Locale = Locale.getDefault()): String {
        val safe = pointCount.coerceAtLeast(0)
        val count = HikeMetricsFormatter.formatCount(safe, locale)
        return if (safe == 1) "$count pt" else "$count pts"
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
        locale: Locale = Locale.getDefault()
    ): String = joinSpeechParts(
        listOf(
            snapshot.title,
            progressStatusText(snapshot, unit, locale),
            metrics.joinToString(separator = ", ") { it.accessibilityPhrase },
            weather?.let { temperatureSpoken(it, unit, locale) }
        )
    )

    fun recordingAccessibilityDescription(
        snapshot: SharedRecordingSnapshot,
        metrics: List<FormattedTrailWidgetMetric>,
        weather: SharedWeatherReading?,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): String = joinSpeechParts(
        listOf(
            recordingTitle(snapshot),
            if (snapshot.pointCount > 0) pointCountText(snapshot.pointCount, locale) else null,
            metrics.joinToString(separator = ", ") { it.accessibilityPhrase },
            weather?.let { temperatureSpoken(it, unit, locale) }
        )
    )

    private fun spokenLabel(kind: TrailWidgetMetricKind): String = when (kind) {
        TrailWidgetMetricKind.ASCENT -> "Ascent"
        TrailWidgetMetricKind.AVERAGE_SPEED -> "Average speed"
        TrailWidgetMetricKind.CURRENT_ELEVATION -> "Elevation"
        TrailWidgetMetricKind.DISTANCE -> "Hiked"
        TrailWidgetMetricKind.LENGTH -> "Length"
    }

    private fun joinSpeechParts(parts: List<String?>): String =
        parts.filterNotNull().filter { it.isNotBlank() }.joinToString(separator = ", ")
}
