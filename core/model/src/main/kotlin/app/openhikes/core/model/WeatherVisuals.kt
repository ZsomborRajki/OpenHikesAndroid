package app.openhikes.core.model

import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Sky cover category driving the adaptive backdrop of the weather detail sheet.
 */
enum class WeatherSkyCover {
    CLEAR,
    PARTLY_CLOUDY,
    OVERCAST,
    RAIN,
    STORM,
    SNOW,
    FOG
}

/**
 * Adaptive gradient backdrop and panel surface tint for the weather detail sheet.
 *
 * Every backdrop and panel tint pair is calibrated to maintain WCAG AA contrast (≥ 4.5:1) with
 * crisp white body text and panel-only quiet text at [QUIET_TEXT_OPACITY].
 */
data class WeatherSky(val cover: WeatherSkyCover, val isDaylight: Boolean) {
    data class Backdrop(val zenithHex: String, val horizonHex: String)

    data class Panel(val tintHex: String, val opacity: Double)

    val backdrop: Backdrop
        get() = if (isDaylight) dayBackdrop(cover) else nightBackdrop(cover)

    val panel: Panel
        get() = if (isDaylight) DAY_PANEL else NIGHT_PANEL

    companion object {
        const val QUIET_TEXT_OPACITY = 0.75
        const val RAIN_CHANCE_TINT_HEX = "#80DAFF"

        private const val DAY_PANEL_OPACITY = 0.34
        private const val NIGHT_PANEL_OPACITY = 0.08
        private val DAY_PANEL = Panel(tintHex = "#0D1A38", opacity = DAY_PANEL_OPACITY)
        private val NIGHT_PANEL = Panel(tintHex = "#FFFFFF", opacity = NIGHT_PANEL_OPACITY)

        val Unknown = WeatherSky(cover = WeatherSkyCover.OVERCAST, isDaylight = true)

        fun fromSnapshot(snapshot: WeatherSnapshot, asOfEpochMillis: Long): WeatherSky = fromIcon(
            icon = snapshot.icon,
            daylight = snapshot.daylight,
            fallbackIsDaylight = snapshot.isDaylight ?: true,
            asOfEpochMillis = asOfEpochMillis
        )

        fun fromIcon(
            icon: WeatherIcon?,
            daylight: WeatherDaylight?,
            fallbackIsDaylight: Boolean = true,
            asOfEpochMillis: Long
        ): WeatherSky {
            if (icon == null) return Unknown
            val isDay = icon.explicitDaylightOrNull() ?: run {
                val sunrise = daylight?.sunriseEpochMillis
                val sunset = daylight?.sunsetEpochMillis
                if (sunrise != null && sunset != null) {
                    asOfEpochMillis in sunrise until sunset
                } else {
                    fallbackIsDaylight
                }
            }
            return WeatherSky(cover = icon.toSkyCover(), isDaylight = isDay)
        }

        private fun dayBackdrop(cover: WeatherSkyCover): Backdrop = when (cover) {
            WeatherSkyCover.CLEAR -> Backdrop("#1E5FAE", "#3C77B1")
            WeatherSkyCover.PARTLY_CLOUDY -> Backdrop("#3A6EA8", "#4F769C")
            WeatherSkyCover.OVERCAST -> Backdrop("#4D6278", "#657585")
            WeatherSkyCover.RAIN -> Backdrop("#3C4E63", "#5D7186")
            WeatherSkyCover.STORM -> Backdrop("#3A435E", "#566078")
            WeatherSkyCover.SNOW -> Backdrop("#53677E", "#637588")
            WeatherSkyCover.FOG -> Backdrop("#59636E", "#6D747C")
        }

        private fun nightBackdrop(cover: WeatherSkyCover): Backdrop = when (cover) {
            WeatherSkyCover.CLEAR -> Backdrop("#070B1E", "#232C55")
            WeatherSkyCover.PARTLY_CLOUDY -> Backdrop("#0E1428", "#2C3552")
            WeatherSkyCover.OVERCAST -> Backdrop("#161B26", "#353D4B")
            WeatherSkyCover.RAIN -> Backdrop("#11161F", "#2D3541")
            WeatherSkyCover.STORM -> Backdrop("#0D0F18", "#2A2C3D")
            WeatherSkyCover.SNOW -> Backdrop("#1B2433", "#3A4555")
            WeatherSkyCover.FOG -> Backdrop("#1C2026", "#3A3F47")
        }
    }
}

/**
 * Pure sRGB color (0..1 channels) for temperature gradient math and WCAG contrast verification.
 */
data class WeatherTint(val red: Double, val green: Double, val blue: Double) {
    fun mixed(with: WeatherTint, fraction: Double): WeatherTint {
        val t = fraction.coerceIn(0.0, 1.0)
        return WeatherTint(
            red = red + (with.red - red) * t,
            green = green + (with.green - green) * t,
            blue = blue + (with.blue - blue) * t
        )
    }

    fun toArgbInt(): Int {
        val r = (red.coerceIn(0.0, 1.0) * CHANNEL_MAX).toInt()
        val g = (green.coerceIn(0.0, 1.0) * CHANNEL_MAX).toInt()
        val b = (blue.coerceIn(0.0, 1.0) * CHANNEL_MAX).toInt()
        return ALPHA_OPAQUE or (r shl RED_SHIFT) or (g shl GREEN_SHIFT) or b
    }

    companion object {
        private const val HEX_LENGTH = 6
        private const val HEX_RADIX = 16
        private const val CHANNEL_MAX = 255.0
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val CHANNEL_MASK = 0xFF
        private const val ALPHA_OPAQUE = 0xFF shl 24

        fun fromHex(hex: String): WeatherTint? {
            val digits = hex.removePrefix("#")
            val raw = digits.takeIf { it.length == HEX_LENGTH }?.toIntOrNull(HEX_RADIX)
            return raw?.let { value ->
                WeatherTint(
                    red = ((value ushr RED_SHIFT) and CHANNEL_MASK) / CHANNEL_MAX,
                    green = ((value ushr GREEN_SHIFT) and CHANNEL_MASK) / CHANNEL_MAX,
                    blue = (value and CHANNEL_MASK) / CHANNEL_MAX
                )
            }
        }
    }
}

/**
 * Shared temperature scale across a week's forecast rows (in °C).
 */
@ConsistentCopyVisibility
data class WeatherTemperatureSpan private constructor(val lowerCelsius: Double, val upperCelsius: Double) {
    fun fraction(celsius: Double): Double {
        if (!celsius.isFinite()) return 0.0
        return ((celsius - lowerCelsius) / (upperCelsius - lowerCelsius)).coerceIn(0.0, 1.0)
    }

    fun extent(lowCelsius: Double, highCelsius: Double): ClosedFloatingPointRange<Double> {
        val a = fraction(lowCelsius)
        val b = fraction(highCelsius)
        return min(a, b)..max(a, b)
    }

    companion object {
        const val NARROWEST = 1.0
        private const val HALF = 2.0

        fun create(lowerCelsius: Double, upperCelsius: Double): WeatherTemperatureSpan {
            val spread = max(upperCelsius - lowerCelsius, NARROWEST)
            val middle = (lowerCelsius + upperCelsius) / HALF
            return WeatherTemperatureSpan(
                lowerCelsius = middle - spread / HALF,
                upperCelsius = middle + spread / HALF
            )
        }

        fun fromDays(days: List<WeatherDaySummary>): WeatherTemperatureSpan? {
            val finiteValues = days.flatMap { listOf(it.lowTemperatureCelsius, it.highTemperatureCelsius) }
                .filter { it.isFinite() }
            val coldest = finiteValues.minOrNull()
            val warmest = finiteValues.maxOrNull()
            return if (coldest != null && warmest != null) create(coldest, warmest) else null
        }
    }
}

/**
 * Absolute temperature-to-color scale laid across the 7-day temperature range bars.
 */
object WeatherTemperatureColor {
    data class Stop(val location: Double, val tint: WeatherTint)

    const val COLDEST_CELSIUS = -20.0
    const val STEP_CELSIUS = 6.0

    val anchors: List<WeatherTint> = listOf(
        "#7B6CF0",
        "#5C7DF2",
        "#4A9BF5",
        "#4DB8F5",
        "#52D0E8",
        "#58D8B8",
        "#93DC5F",
        "#F0D64B",
        "#F7A53C",
        "#F0613F",
        "#D93A5C"
    ).mapNotNull(WeatherTint::fromHex)

    fun tint(celsius: Double): WeatherTint {
        val first = anchors.first()
        val last = anchors.last()
        val position = (celsius - COLDEST_CELSIUS) / STEP_CELSIUS
        return when {
            !celsius.isFinite() || position <= 0.0 -> first
            position >= (anchors.size - 1).toDouble() -> last
            else -> {
                val index = floor(position).toInt()
                anchors[index].mixed(anchors[index + 1], position - index.toDouble())
            }
        }
    }

    fun stops(span: WeatherTemperatureSpan): List<Stop> {
        val between = anchors.indices
            .map { COLDEST_CELSIUS + it * STEP_CELSIUS }
            .filter { it > span.lowerCelsius && it < span.upperCelsius }
        val temperatures = buildList {
            add(span.lowerCelsius)
            addAll(between)
            add(span.upperCelsius)
        }
        return temperatures.map { celsius ->
            Stop(location = span.fraction(celsius), tint = tint(celsius))
        }
    }
}

/**
 * Cosine sun-arc curve across a single day anchored by sunrise and sunset.
 */
@ConsistentCopyVisibility
data class WeatherSunPath private constructor(val sunriseEpochMillis: Long, val sunsetEpochMillis: Long) {
    val noonEpochMillis: Long
        get() = sunriseEpochMillis + (sunsetEpochMillis - sunriseEpochMillis) / 2L

    /**
     * Sun angle in radians: `0` at solar noon, `-PI` at prior midnight, `+PI` at following midnight.
     */
    fun phase(epochMillis: Long): Double {
        val turn = (epochMillis - noonEpochMillis).toDouble() / DAY_MILLIS.toDouble() * TWO_PI
        return turn.coerceIn(-PI, PI)
    }

    fun height(epochMillis: Long): Double = cos(phase(epochMillis))

    val horizon: Double
        get() = height(sunriseEpochMillis)

    fun isUp(epochMillis: Long): Boolean = epochMillis in sunriseEpochMillis until sunsetEpochMillis

    companion object {
        private const val DAY_MILLIS = 86_400_000L
        private const val TWO_PI = 2.0 * PI

        fun from(daylight: WeatherDaylight): WeatherSunPath? {
            val sunrise = daylight.sunriseEpochMillis
            val sunset = daylight.sunsetEpochMillis
            return if (sunrise != null && sunset != null) create(sunrise, sunset) else null
        }

        fun create(sunriseEpochMillis: Long, sunsetEpochMillis: Long): WeatherSunPath? {
            val length = sunsetEpochMillis - sunriseEpochMillis
            if (length <= 0L || length >= DAY_MILLIS) return null
            return WeatherSunPath(sunriseEpochMillis, sunsetEpochMillis)
        }
    }
}

/**
 * Pure astronomical computation of civil twilight end (sun 6° below horizon) from latitude and
 * sunset instant, returning `null` above polar circles when the sun does not dip 6° below horizon.
 */
object SolarCivilDusk {
    private const val DAYS_IN_YEAR = 365.0
    private const val EQUINOX_OFFSET_DAYS = 81.0
    private const val AXIAL_TILT_DEGREES = 23.44
    private const val SUNSET_ZENITH_DEGREES = 90.833
    private const val CIVIL_DUSK_ZENITH_DEGREES = 96.0
    private const val DEGREES_PER_HOUR = 15.0
    private const val MILLIS_PER_HOUR = 3_600_000.0
    private const val MAX_LATITUDE_DEGREES = 89.9
    private const val TWO_PI = 2.0 * PI
    private const val DEGREES_TO_RADIANS = PI / 180.0
    private const val RADIANS_TO_DEGREES = 180.0 / PI

    fun civilDuskEpochMillis(latitude: Double, sunsetEpochMillis: Long?): Long? {
        if (sunsetEpochMillis == null || !latitude.isFinite()) return null
        val clampedLat = latitude.coerceIn(-MAX_LATITUDE_DEGREES, MAX_LATITUDE_DEGREES)
        val dayOfYear = Instant.ofEpochMilli(sunsetEpochMillis).atZone(ZoneOffset.UTC).dayOfYear
        val declinationRad = AXIAL_TILT_DEGREES * DEGREES_TO_RADIANS *
            sin(TWO_PI * (dayOfYear - EQUINOX_OFFSET_DAYS) / DAYS_IN_YEAR)
        val latRad = clampedLat * DEGREES_TO_RADIANS
        val sunsetHourAngle = hourAngleDegrees(latRad, declinationRad, SUNSET_ZENITH_DEGREES)
        val duskHourAngle = hourAngleDegrees(latRad, declinationRad, CIVIL_DUSK_ZENITH_DEGREES)
        val deltaDegrees = if (sunsetHourAngle != null && duskHourAngle != null) {
            duskHourAngle - sunsetHourAngle
        } else {
            null
        }
        return deltaDegrees?.takeIf { it > 0.0 }?.let { delta ->
            sunsetEpochMillis + (delta / DEGREES_PER_HOUR * MILLIS_PER_HOUR).toLong()
        }
    }

    private fun hourAngleDegrees(latRad: Double, declRad: Double, zenithDegrees: Double): Double? {
        val cosZenith = cos(zenithDegrees * DEGREES_TO_RADIANS)
        val denominator = cos(latRad) * cos(declRad)
        val cosH = if (denominator != 0.0) (cosZenith - sin(latRad) * sin(declRad)) / denominator else null
        return cosH?.takeIf { it in -1.0..1.0 }?.let { acos(it) * RADIANS_TO_DEGREES }
    }

    /**
     * Fallback dew-point estimation (Magnus formula) when a response omits hourly dew point.
     */
    fun estimateDewPointCelsius(temperatureCelsius: Double, humidityFraction: Double): Double {
        val rh = (humidityFraction.coerceIn(MIN_RH_FRACTION, 1.0)) * PERCENT_SCALE
        val gamma = ln(rh / PERCENT_SCALE) +
            (MAGNUS_A * temperatureCelsius) / (MAGNUS_B + temperatureCelsius)
        return (MAGNUS_B * gamma) / (MAGNUS_A - gamma)
    }

    private const val MIN_RH_FRACTION = 0.01
    private const val PERCENT_SCALE = 100.0
    private const val MAGNUS_A = 17.625
    private const val MAGNUS_B = 243.04
}
