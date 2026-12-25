package app.openhikes.core.model

import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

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
