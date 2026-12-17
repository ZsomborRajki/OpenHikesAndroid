package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Wind speed split into its numeric figure and abbreviated unit for the compass rose center.
 */
data class WindSpeedParts(val figure: String, val unit: String)

/**
 * Single locale- and unit-aware formatter for every weather figure shown on the floating badge,
 * forecast detail sheet, and TalkBack announcements so visual and spoken values never diverge.
 */
@Suppress("TooManyFunctions")
object WeatherReadingFormatter {
    const val PRECIPITATION_CHANCE_FLOOR = 0.05

    private const val EM_DASH = "\u2014"
    private const val DEGREE_SIGN = "\u00B0"
    private const val FAHRENHEIT_SCALE = 9.0 / 5.0
    private const val FAHRENHEIT_OFFSET = 32.0
    private const val MPS_TO_KMH = 3.6
    private const val MPS_TO_MPH = 2.23693629
    private const val HPA_TO_INHG = 0.029529983071445
    private const val METERS_PER_KILOMETER = 1_000.0
    private const val METERS_PER_MILE = 1_609.344
    private const val MM_PER_INCH = 25.4
    private const val PERCENT_SCALE = 100.0
    private const val COMPASS_SECTOR_DEGREES = 22.5
    private const val FULL_CIRCLE_DEGREES = 360.0
    private const val SECONDS_PER_MINUTE = 60L
    private const val MINUTES_PER_HOUR = 60L
    private const val HOURS_PER_DAY = 24L
    private const val INHG_DECIMALS = 2
    private const val SMALL_VISIBILITY_THRESHOLD = 10.0

    private val compassPoints = listOf(
        "N",
        "NNE",
        "NE",
        "ENE",
        "E",
        "ESE",
        "SE",
        "SSE",
        "S",
        "SSW",
        "SW",
        "WSW",
        "W",
        "WNW",
        "NW",
        "NNW"
    )

    fun roundedTemperatureDegrees(celsius: Double?, unit: DistanceUnit): Int? {
        if (celsius == null || !celsius.isFinite()) return null
        val converted = when (unit) {
            DistanceUnit.METRIC -> celsius
            DistanceUnit.IMPERIAL -> celsius * FAHRENHEIT_SCALE + FAHRENHEIT_OFFSET
        }
        return converted.roundToInt()
    }

    fun formatTemperatureNarrow(celsius: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        val rounded = roundedTemperatureDegrees(celsius, unit) ?: return EM_DASH
        val number = NumberFormat.getIntegerInstance(locale).format(rounded)
        return "$number$DEGREE_SIGN"
    }

    fun formatTemperatureSpoken(celsius: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        val rounded = roundedTemperatureDegrees(celsius, unit) ?: return EM_DASH
        val number = NumberFormat.getIntegerInstance(locale).format(rounded)
        val unitWord = when (unit) {
            DistanceUnit.METRIC -> if (rounded == 1 || rounded == -1) "degree Celsius" else "degrees Celsius"
            DistanceUnit.IMPERIAL -> if (rounded == 1 || rounded == -1) "degree Fahrenheit" else "degrees Fahrenheit"
        }
        return "$number $unitWord"
    }

    fun formatPercentage(fraction: Double?, locale: Locale = Locale.getDefault()): String {
        if (fraction == null || !fraction.isFinite()) return EM_DASH
        val percent = (fraction * PERCENT_SCALE).roundToInt().coerceIn(0, PERCENT_SCALE.toInt())
        return "${NumberFormat.getIntegerInstance(locale).format(percent)}%"
    }

    fun formatPrecipitationChance(chance: Double?, locale: Locale = Locale.getDefault()): String? {
        if (chance == null || !chance.isFinite() || chance < PRECIPITATION_CHANCE_FLOOR) return null
        return formatPercentage(chance, locale)
    }

    fun windSpeedParts(
        metersPerSecond: Double?,
        unit: DistanceUnit,
        locale: Locale = Locale.getDefault()
    ): WindSpeedParts {
        if (metersPerSecond == null || !metersPerSecond.isFinite()) return WindSpeedParts(EM_DASH, "")
        val (value, unitLabel) = when (unit) {
            DistanceUnit.METRIC -> metersPerSecond * MPS_TO_KMH to "km/h"
            DistanceUnit.IMPERIAL -> metersPerSecond * MPS_TO_MPH to "mph"
        }
        val rounded = max(0, value.roundToInt())
        return WindSpeedParts(
            figure = NumberFormat.getIntegerInstance(locale).format(rounded),
            unit = unitLabel
        )
    }

    fun formatWindSpeed(metersPerSecond: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        val parts = windSpeedParts(metersPerSecond, unit, locale)
        return if (parts.unit.isEmpty()) parts.figure else "${parts.figure} ${parts.unit}"
    }

    fun windDirection(degrees: Double?): String? {
        if (degrees == null || !degrees.isFinite()) return null
        val sector = (degrees / COMPASS_SECTOR_DEGREES).roundToInt()
        val count = compassPoints.size
        return compassPoints[((sector % count) + count) % count]
    }

    fun windBearing(degrees: Double?, locale: Locale = Locale.getDefault()): String? =
        degrees?.takeIf { it.isFinite() }?.let { validDegrees ->
            windDirection(validDegrees)?.let { point ->
                val normalized = ((validDegrees % FULL_CIRCLE_DEGREES) + FULL_CIRCLE_DEGREES) % FULL_CIRCLE_DEGREES
                val rounded = normalized.roundToInt() % FULL_CIRCLE_DEGREES.toInt()
                val formattedDeg = NumberFormat.getIntegerInstance(locale).format(rounded)
                "$formattedDeg$DEGREE_SIGN $point"
            }
        }

    fun formatWindSpoken(wind: WeatherWind?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String? {
        if (wind == null || !wind.hasAnyMeasurement) return null
        val speed = wind.speedMetersPerSecond?.takeIf { it.isFinite() }?.let { formatWindSpeed(it, unit, locale) }
        val direction = windDirection(wind.directionDegrees)
        val gust = wind.gustMetersPerSecond?.takeIf { it.isFinite() }?.let { formatWindSpeed(it, unit, locale) }
        val base = when {
            speed != null && direction != null -> "$speed $direction"
            speed != null -> speed
            else -> windBearing(wind.directionDegrees, locale)
        }
        return when {
            base != null && gust != null -> "$base, gusting $gust"
            base != null -> base
            gust != null -> "Gusts $gust"
            else -> null
        }
    }

    fun formatPressure(hpa: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        if (hpa == null || !hpa.isFinite()) return EM_DASH
        return when (unit) {
            DistanceUnit.METRIC -> "${formatDecimal(hpa, maxFractionDigits = 0, locale = locale)} hPa"
            DistanceUnit.IMPERIAL -> {
                val inHg = formatDecimal(hpa * HPA_TO_INHG, maxFractionDigits = INHG_DECIMALS, locale = locale)
                "$inHg inHg"
            }
        }
    }

    fun formatVisibility(meters: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        if (meters == null || !meters.isFinite()) return EM_DASH
        val safeMeters = meters.coerceAtLeast(0.0)
        return when (unit) {
            DistanceUnit.METRIC -> {
                val km = safeMeters / METERS_PER_KILOMETER
                val decimals = if (km < SMALL_VISIBILITY_THRESHOLD) 1 else 0
                "${formatDecimal(km, decimals, locale)} km"
            }
            DistanceUnit.IMPERIAL -> {
                val miles = safeMeters / METERS_PER_MILE
                val decimals = if (miles < SMALL_VISIBILITY_THRESHOLD) 1 else 0
                "${formatDecimal(miles, decimals, locale)} mi"
            }
        }
    }

    fun formatPrecipitation(mmPerHour: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        if (mmPerHour == null || !mmPerHour.isFinite()) return EM_DASH
        val safeMm = mmPerHour.coerceAtLeast(0.0)
        return when (unit) {
            DistanceUnit.METRIC -> "${formatDecimal(safeMm, maxFractionDigits = 1, locale = locale)} mm/h"
            DistanceUnit.IMPERIAL -> {
                val inches = formatDecimal(safeMm / MM_PER_INCH, maxFractionDigits = 1, locale = locale)
                "$inches in/h"
            }
        }
    }

    fun uvCategoryLabel(category: WeatherUvCategory): String = when (category) {
        WeatherUvCategory.LOW -> "Low"
        WeatherUvCategory.MODERATE -> "Moderate"
        WeatherUvCategory.HIGH -> "High"
        WeatherUvCategory.VERY_HIGH -> "Very High"
        WeatherUvCategory.EXTREME -> "Extreme"
    }

    fun formatUvIndex(uvIndex: WeatherUvIndex, locale: Locale = Locale.getDefault()): String {
        val number = NumberFormat.getIntegerInstance(locale).format(uvIndex.value)
        return "$number ${uvCategoryLabel(uvIndex.category)}"
    }

    /**
     * Floors remaining walking light down to whole minutes so the display never flatters a hiker
     * approaching dusk.
     */
    fun formatRemainingLight(seconds: Long, locale: Locale = Locale.getDefault()): String {
        val totalMinutes = floor(max(0L, seconds).toDouble() / SECONDS_PER_MINUTE.toDouble()).toLong()
        val hours = totalMinutes / MINUTES_PER_HOUR
        val minutes = totalMinutes % MINUTES_PER_HOUR
        val fmt = NumberFormat.getIntegerInstance(locale)
        return when {
            hours > 0L && minutes > 0L -> "${fmt.format(hours)} hr ${fmt.format(minutes)} min"
            hours > 0L -> "${fmt.format(hours)} hr"
            else -> "${fmt.format(minutes)} min"
        }
    }

    /**
     * Formats reading age using at most two descending units (days, hours, minutes, or seconds
     * when under one minute).
     */
    fun formatAge(seconds: Long, locale: Locale = Locale.getDefault()): String {
        val clamped = max(0L, seconds)
        if (clamped < SECONDS_PER_MINUTE) {
            return formatUnitCount(clamped, "second", "seconds", locale)
        }
        val totalMinutes = clamped / SECONDS_PER_MINUTE
        val totalHours = totalMinutes / MINUTES_PER_HOUR
        val days = totalHours / HOURS_PER_DAY
        val remHours = totalHours % HOURS_PER_DAY
        val remMinutes = totalMinutes % MINUTES_PER_HOUR
        val parts = buildList {
            if (days > 0L) add(formatUnitCount(days, "day", "days", locale))
            if (remHours > 0L) add(formatUnitCount(remHours, "hour", "hours", locale))
            if (remMinutes > 0L && size < 2) add(formatUnitCount(remMinutes, "minute", "minutes", locale))
        }
        return parts.joinToString(", ")
    }

    private fun formatUnitCount(count: Long, singular: String, plural: String, locale: Locale): String {
        val number = NumberFormat.getIntegerInstance(locale).format(count)
        return "$number ${if (count == 1L) singular else plural}"
    }

    private fun formatDecimal(value: Double, maxFractionDigits: Int, locale: Locale): String =
        NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 0
            maximumFractionDigits = maxFractionDigits
        }.format(value)
}
