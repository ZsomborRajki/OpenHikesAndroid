package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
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
 *
 * Units and durations come from ICU through [LocaleUnits]; compass points, UV categories and the
 * wind sentence come from [WeatherWords], since ICU has none of them.
 */
@Suppress("TooManyFunctions")
object WeatherReadingFormatter {
    const val PRECIPITATION_CHANCE_FLOOR = 0.05

    private const val EM_DASH = "\u2014"
    private const val DEGREE_SIGN = "\u00B0"
    private const val LEFT_TO_RIGHT_ISOLATE = "\u2066"
    private const val POP_DIRECTIONAL_ISOLATE = "\u2069"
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

    private const val COMPASS_POINT_COUNT = 16

    fun roundedTemperatureDegrees(celsius: Double?, unit: DistanceUnit): Int? {
        if (celsius == null || !celsius.isFinite()) return null
        val converted = when (unit) {
            DistanceUnit.METRIC -> celsius
            DistanceUnit.IMPERIAL -> celsius * FAHRENHEIT_SCALE + FAHRENHEIT_OFFSET
        }
        return converted.roundToInt()
    }

    /**
     * The temperature as a figure and a degree sign: `12°`, `-12°`.
     *
     * A reading below zero is set apart as left-to-right text (a left-to-right isolate around it),
     * so it reads `-12°` in a right-to-left layout too. Without it the minus sign, which has no
     * direction of its own, takes the paragraph's and is drawn after the figure (`12°-`). A true
     * minus sign would not help, for it has no direction either, so each locale keeps its own (`−` in
     * Croatian). Digits and the degree sign hold together by themselves, so a reading at or above
     * zero carries nothing extra. The isolate's two marks are format characters: they draw nothing
     * and take no width.
     */
    fun formatTemperatureNarrow(celsius: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        val rounded = roundedTemperatureDegrees(celsius, unit) ?: return EM_DASH
        val number = LocaleUnits.of(locale).integer.format(rounded.toLong())
        val reading = "$number$DEGREE_SIGN"
        return if (rounded < 0) "$LEFT_TO_RIGHT_ISOLATE$reading$POP_DIRECTIONAL_ISOLATE" else reading
    }

    fun formatTemperatureSpoken(celsius: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        val rounded = roundedTemperatureDegrees(celsius, unit) ?: return EM_DASH
        val units = LocaleUnits.of(locale)
        val formatter = when (unit) {
            DistanceUnit.METRIC -> units.celsiusWide
            DistanceUnit.IMPERIAL -> units.fahrenheitWide
        }
        return formatter.format(rounded.toLong()).toString()
    }

    fun formatPercentage(fraction: Double?, locale: Locale = Locale.getDefault()): String {
        if (fraction == null || !fraction.isFinite()) return EM_DASH
        val percent = (fraction * PERCENT_SCALE).roundToInt().coerceIn(0, PERCENT_SCALE.toInt())
        return LocaleUnits.of(locale).percent.format(percent.toLong()).toString()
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
        val units = LocaleUnits.of(locale)
        val rounded = max(0, windValue(metersPerSecond, unit).roundToInt()).toLong()
        val figure = units.integer.format(rounded).toString()
        val whole = windFormatter(units, unit).format(rounded.toDouble(), 0)
        val at = whole.indexOf(figure)
        val unitText = if (at < 0) whole else whole.removeRange(at, at + figure.length).trim()
        return WindSpeedParts(figure = figure, unit = unitText)
    }

    fun formatWindSpeed(metersPerSecond: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        if (metersPerSecond == null || !metersPerSecond.isFinite()) return EM_DASH
        val rounded = max(0, windValue(metersPerSecond, unit).roundToInt())
        return windFormatter(LocaleUnits.of(locale), unit).format(rounded.toDouble(), 0)
    }

    private fun windValue(metersPerSecond: Double, unit: DistanceUnit): Double = when (unit) {
        DistanceUnit.METRIC -> metersPerSecond * MPS_TO_KMH
        DistanceUnit.IMPERIAL -> metersPerSecond * MPS_TO_MPH
    }

    private fun windFormatter(units: LocaleUnits, unit: DistanceUnit): LocaleUnits.Fixed = when (unit) {
        DistanceUnit.METRIC -> units.kilometersPerHourShort
        DistanceUnit.IMPERIAL -> units.milesPerHourShort
    }

    /**
     * The sixteen-point compass point the wind blows from, in [words]' language: `NW`, or `NV` in
     * Swedish. `null` where the bearing is not a number.
     */
    fun windDirection(degrees: Double?, words: WeatherWords): String? {
        if (degrees == null || !degrees.isFinite()) return null
        val sector = (degrees / COMPASS_SECTOR_DEGREES).roundToInt()
        return words.compassPoint(((sector % COMPASS_POINT_COUNT) + COMPASS_POINT_COUNT) % COMPASS_POINT_COUNT)
    }

    fun windBearing(degrees: Double?, words: WeatherWords, locale: Locale = Locale.getDefault()): String? =
        degrees?.takeIf { it.isFinite() }?.let { validDegrees ->
            windDirection(validDegrees, words)?.let { point ->
                val normalized = ((validDegrees % FULL_CIRCLE_DEGREES) + FULL_CIRCLE_DEGREES) % FULL_CIRCLE_DEGREES
                val rounded = normalized.roundToInt() % FULL_CIRCLE_DEGREES.toInt()
                val formattedDeg = LocaleUnits.of(locale).integer.format(rounded.toLong())
                "$formattedDeg$DEGREE_SIGN $point"
            }
        }

    fun formatWindSpoken(
        wind: WeatherWind?,
        unit: DistanceUnit,
        words: WeatherWords,
        locale: Locale = Locale.getDefault()
    ): String? {
        if (wind == null || !wind.hasAnyMeasurement) return null
        val speed = wind.speedMetersPerSecond?.takeIf { it.isFinite() }?.let { formatWindSpeed(it, unit, locale) }
        val direction = windDirection(wind.directionDegrees, words)
        val gust = wind.gustMetersPerSecond?.takeIf { it.isFinite() }?.let { formatWindSpeed(it, unit, locale) }
        val base = when {
            speed != null && direction != null -> words.windFrom(speed, direction)
            speed != null -> speed
            else -> windBearing(wind.directionDegrees, words, locale)
        }
        return when {
            base != null && gust != null -> words.windGusting(base, gust)
            base != null -> base
            gust != null -> words.gustsOnly(gust)
            else -> null
        }
    }

    fun formatPressure(hpa: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        if (hpa == null || !hpa.isFinite()) return EM_DASH
        val units = LocaleUnits.of(locale)
        return when (unit) {
            DistanceUnit.METRIC -> units.hectopascals.format(hpa, maxFractionDigits = 0)
            DistanceUnit.IMPERIAL -> units.inchesOfMercury.format(hpa * HPA_TO_INHG, maxFractionDigits = INHG_DECIMALS)
        }
    }

    fun formatVisibility(meters: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        if (meters == null || !meters.isFinite()) return EM_DASH
        val safeMeters = meters.coerceAtLeast(0.0)
        val units = LocaleUnits.of(locale)
        return when (unit) {
            DistanceUnit.METRIC -> {
                val km = safeMeters / METERS_PER_KILOMETER
                units.kilometersUpTo.format(km, if (km < SMALL_VISIBILITY_THRESHOLD) 1 else 0)
            }
            DistanceUnit.IMPERIAL -> {
                val miles = safeMeters / METERS_PER_MILE
                units.milesUpTo.format(miles, if (miles < SMALL_VISIBILITY_THRESHOLD) 1 else 0)
            }
        }
    }

    fun formatPrecipitation(mmPerHour: Double?, unit: DistanceUnit, locale: Locale = Locale.getDefault()): String {
        if (mmPerHour == null || !mmPerHour.isFinite()) return EM_DASH
        val safeMm = mmPerHour.coerceAtLeast(0.0)
        val units = LocaleUnits.of(locale)
        return when (unit) {
            DistanceUnit.METRIC -> units.millimetersPerHour.format(safeMm, maxFractionDigits = 1)
            DistanceUnit.IMPERIAL -> units.inchesPerHour.format(safeMm / MM_PER_INCH, maxFractionDigits = 1)
        }
    }

    fun uvCategoryLabel(category: WeatherUvCategory, words: WeatherWords): String = words.uvCategory(category)

    fun formatUvIndex(uvIndex: WeatherUvIndex, words: WeatherWords, locale: Locale = Locale.getDefault()): String {
        val number = LocaleUnits.of(locale).integer.format(uvIndex.value.toLong()).toString()
        return words.uvIndex(number, words.uvCategory(uvIndex.category))
    }

    /**
     * Floors remaining walking light down to whole minutes so the display never flatters a hiker
     * approaching dusk.
     */
    fun formatRemainingLight(seconds: Long, locale: Locale = Locale.getDefault()): String {
        val totalMinutes = floor(max(0L, seconds).toDouble() / SECONDS_PER_MINUTE.toDouble()).toLong()
        val hours = totalMinutes / MINUTES_PER_HOUR
        val minutes = totalMinutes % MINUTES_PER_HOUR
        val units = LocaleUnits.of(locale)
        val short = units.shortDuration
        return when {
            hours > 0L && minutes > 0L -> units.narrowUnitList.format(short.hours(hours), short.minutes(minutes))
            hours > 0L -> short.hours(hours)
            else -> short.minutes(minutes)
        }
    }

    /**
     * Formats reading age using at most two descending units (days, hours, minutes, or seconds
     * when under one minute).
     */
    fun formatAge(seconds: Long, locale: Locale = Locale.getDefault()): String {
        val clamped = max(0L, seconds)
        val units = LocaleUnits.of(locale)
        val wide = units.wideDuration
        if (clamped < SECONDS_PER_MINUTE) {
            return wide.seconds(clamped)
        }
        val totalMinutes = clamped / SECONDS_PER_MINUTE
        val totalHours = totalMinutes / MINUTES_PER_HOUR
        val days = totalHours / HOURS_PER_DAY
        val remHours = totalHours % HOURS_PER_DAY
        val remMinutes = totalMinutes % MINUTES_PER_HOUR
        val parts = buildList {
            if (days > 0L) add(wide.days(days))
            if (remHours > 0L) add(wide.hours(remHours))
            if (remMinutes > 0L && size < 2) add(wide.minutes(remMinutes))
        }
        return units.wideUnitList.format(parts)
    }
}
