package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkTimeLeft
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Locale-aware formatter for hiking distances, elevations, speeds, durations, and dates.
 *
 * Units, their plurals and the way two of them sit together come from ICU through [LocaleUnits],
 * in the hiker's language, so nothing here needs a `Context` or loads a resource on a tick.
 */
@Suppress("TooManyFunctions")
object HikeMetricsFormatter {
    private const val METERS_PER_KILOMETER = 1000.0
    private const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.280839895
    private const val SHORT_DISTANCE_FEET_THRESHOLD = 528.0
    private const val METRIC_KM_THRESHOLD_METERS = 1000.0
    private const val MPS_TO_KMH = 3.6
    private const val MPS_TO_MPH = 2.23693629
    private const val SECONDS_PER_MINUTE = 60L
    private const val MINUTES_PER_HOUR = 60L
    private const val HIGH_DISTANCE_DECIMALS_THRESHOLD = 100.0
    private const val PERCENT_SCALE = 100.0
    private const val MAX_PERCENT = 100

    fun formatDistance(meters: Double, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        val safeMeters = meters.coerceAtLeast(0.0)
        val units = LocaleUnits.of(locale)
        return when (unit) {
            DistanceUnit.METRIC -> if (safeMeters >= METRIC_KM_THRESHOLD_METERS) {
                val km = safeMeters / METERS_PER_KILOMETER
                units.kilometersShort.format(km, if (km >= HIGH_DISTANCE_DECIMALS_THRESHOLD) 0 else 1)
            } else {
                units.metersShort.format(safeMeters, 0)
            }

            DistanceUnit.IMPERIAL -> {
                val feet = safeMeters * FEET_PER_METER
                if (feet < SHORT_DISTANCE_FEET_THRESHOLD) {
                    units.feetShort.format(feet, 0)
                } else {
                    val miles = safeMeters / METERS_PER_MILE
                    units.milesShort.format(miles, if (miles >= HIGH_DISTANCE_DECIMALS_THRESHOLD) 0 else 1)
                }
            }
        }
    }

    fun formatSpokenDistance(meters: Double, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        val safeMeters = meters.coerceAtLeast(0.0)
        val units = LocaleUnits.of(locale)
        return when (unit) {
            DistanceUnit.METRIC -> if (safeMeters >= METRIC_KM_THRESHOLD_METERS) {
                units.kilometersWide.format(safeMeters / METERS_PER_KILOMETER, 1)
            } else {
                units.metersWide.format(safeMeters, 0)
            }

            DistanceUnit.IMPERIAL -> {
                val feet = safeMeters * FEET_PER_METER
                if (feet < SHORT_DISTANCE_FEET_THRESHOLD) {
                    units.feetWide.format(feet, 0)
                } else {
                    units.milesWide.format(safeMeters / METERS_PER_MILE, 1)
                }
            }
        }
    }

    fun formatElevation(meters: Double, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String =
        when (unit) {
            DistanceUnit.METRIC -> LocaleUnits.of(locale).metersShort.format(meters, 0)
            DistanceUnit.IMPERIAL -> LocaleUnits.of(locale).feetShort.format(meters * FEET_PER_METER, 0)
        }

    fun formatSpokenElevation(meters: Double, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String =
        when (unit) {
            DistanceUnit.METRIC -> LocaleUnits.of(locale).metersWide.format(meters, 0)
            DistanceUnit.IMPERIAL -> LocaleUnits.of(locale).feetWide.format(meters * FEET_PER_METER, 0)
        }

    fun formatSpeed(metersPerSecond: Double, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String =
        when (unit) {
            DistanceUnit.METRIC -> LocaleUnits.of(locale).kilometersPerHourShort.format(metersPerSecond * MPS_TO_KMH, 1)
            DistanceUnit.IMPERIAL -> LocaleUnits.of(locale).milesPerHourShort.format(metersPerSecond * MPS_TO_MPH, 1)
        }

    fun formatSpokenSpeed(metersPerSecond: Double, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String =
        when (unit) {
            DistanceUnit.METRIC -> LocaleUnits.of(locale).kilometersPerHourWide.format(metersPerSecond * MPS_TO_KMH, 1)
            DistanceUnit.IMPERIAL -> LocaleUnits.of(locale).milesPerHourWide.format(metersPerSecond * MPS_TO_MPH, 1)
        }

    fun formatAccuracy(
        horizontalAccuracyMeters: Double,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): String = "±${formatDistance(horizontalAccuracyMeters, unit, locale)}"

    fun formatCount(count: Int, locale: Locale = Locale.getDefault()): String =
        LocaleUnits.of(locale).integer.format(count.toLong()).toString()

    /**
     * The compact clock of stats, rows and notifications: `45s`, `12m`, `1h`, `1h 30m` in English,
     * each language's own unit abbreviations elsewhere: `1 ч 30 мин`, `1 год 30 хв`.
     */
    fun formatDuration(seconds: Double, locale: Locale = Locale.getDefault()): String {
        val units = LocaleUnits.of(locale)
        return durationParts(seconds, units.compactDuration) { hours, minutes -> "$hours $minutes" }
    }

    /** [formatDuration] spelled out for TalkBack: `1 hour 30 minutes`, `1 second`. */
    fun formatSpokenDuration(seconds: Double, locale: Locale = Locale.getDefault()): String {
        val units = LocaleUnits.of(locale)
        return durationParts(seconds, units.wideDuration) { hours, minutes ->
            units.narrowUnitList.format(hours, minutes)
        }
    }

    /**
     * Time already spent on the compact clock, in whole minutes rounded down: `0m`, `12m`, `1h 5m`.
     * For a figure that stands still between two widget redraws, where seconds would read as a
     * clock that had stopped; a walk is not credited with a minute it has not finished.
     */
    fun formatElapsed(seconds: Double, locale: Locale = Locale.getDefault()): String {
        val units = LocaleUnits.of(locale)
        return elapsedParts(seconds, units.compactDuration) { hours, minutes -> "$hours $minutes" }
    }

    /** [formatElapsed] spelled out for TalkBack: `1 hour 5 minutes`. */
    fun formatSpokenElapsed(seconds: Double, locale: Locale = Locale.getDefault()): String {
        val units = LocaleUnits.of(locale)
        return elapsedParts(seconds, units.wideDuration) { hours, minutes ->
            units.narrowUnitList.format(hours, minutes)
        }
    }

    private inline fun elapsedParts(
        seconds: Double,
        width: LocaleUnits.DurationUnits,
        join: (hours: String, minutes: String) -> String
    ): String {
        val totalMinutes = if (seconds.isFinite()) seconds.coerceAtLeast(0.0).toLong() / SECONDS_PER_MINUTE else 0L
        val hours = totalMinutes / MINUTES_PER_HOUR
        val minutes = totalMinutes % MINUTES_PER_HOUR
        return when {
            hours > 0 && minutes > 0 -> join(width.hours(hours), width.minutes(minutes))
            hours > 0 -> width.hours(hours)
            else -> width.minutes(minutes)
        }
    }

    /**
     * Seconds under a minute, whole minutes under an hour, and hours and minutes past it; [join]
     * sets an hour beside its minutes. The compact clock joins them with a space in every language
     * the app ships, `1 h 30 min`, as the iOS app does in nearly all of them: ICU's narrow list puts
     * a word between them in some (`1 h i 30 min`, `1 ó és 30 p`), which reads as a sentence in a
     * stat tile.
     */
    private inline fun durationParts(
        seconds: Double,
        width: LocaleUnits.DurationUnits,
        join: (hours: String, minutes: String) -> String
    ): String {
        val totalSeconds = seconds.roundToLong().coerceAtLeast(0L)
        val totalMinutes = totalSeconds / SECONDS_PER_MINUTE
        val hours = totalMinutes / MINUTES_PER_HOUR
        val minutes = totalMinutes % MINUTES_PER_HOUR
        return when {
            hours > 0 && minutes > 0 -> join(width.hours(hours), width.minutes(minutes))
            hours > 0 -> width.hours(hours)
            totalMinutes > 0 -> width.minutes(totalMinutes)
            else -> width.seconds(totalSeconds % SECONDS_PER_MINUTE)
        }
    }

    fun formatDate(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withLocale(locale)
        .withZone(zoneId)
        .format(Instant.ofEpochMilli(epochMillis))

    fun formatHikeSubtitle(
        distanceMeters: Double,
        dateEpochMillis: Long,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): String = "${formatDistance(distanceMeters, unit, locale)} · ${formatDate(dateEpochMillis, locale)}"

    fun wholePercent(fraction: Double): Int = if (!fraction.isFinite()) {
        0
    } else {
        (
            fraction.coerceIn(
                0.0,
                1.0
            ) * PERCENT_SCALE
            ).roundToInt().coerceIn(0, MAX_PERCENT)
    }

    fun formatPercent(fraction: Double, locale: Locale = Locale.getDefault()): String =
        LocaleUnits.of(locale).percent.format(wholePercent(fraction).toLong()).toString()

    /**
     * A walk's time left on the compact clock, in [WalkTimeLeft.minutesLeft]'s whole minutes, as the
     * map's capsule reads it: `3h 38m`. The words around it are the caller's string resource.
     */
    fun formatWalkTimeLeft(seconds: Double, locale: Locale = Locale.getDefault()): String =
        formatDuration(WalkTimeLeft.minutesLeft(seconds) * SECONDS_PER_MINUTE.toDouble(), locale)

    fun formatDateTime(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale)
        .withZone(zoneId)
        .format(Instant.ofEpochMilli(epochMillis))

    fun formatTimeOfDay(
        epochMillis: Long,
        locale: Locale = Locale.getDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        .withLocale(locale)
        .withZone(zoneId)
        .format(Instant.ofEpochMilli(epochMillis))

    fun distanceInMajorUnit(meters: Double, unit: DistanceUnit): Double {
        val safeMeters = meters.coerceAtLeast(0.0)
        return when (unit) {
            DistanceUnit.METRIC -> safeMeters / METERS_PER_KILOMETER
            DistanceUnit.IMPERIAL -> safeMeters / METERS_PER_MILE
        }
    }

    fun majorDistanceUnitLabel(unit: DistanceUnit, locale: Locale = Locale.getDefault()): String = when (unit) {
        DistanceUnit.METRIC -> LocaleUnits.of(locale).kilometerSymbol
        DistanceUnit.IMPERIAL -> LocaleUnits.of(locale).mileSymbol
    }
}
