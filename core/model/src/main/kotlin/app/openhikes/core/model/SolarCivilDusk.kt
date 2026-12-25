package app.openhikes.core.model

import kotlin.math.ln

object SolarCivilDusk {
    private const val BEFORE_SUNSET_MILLIS = 3L * 60 * 60 * 1_000

    /**
     * The evening of a forecast sunset. Look a few hours earlier to stay in the same solar
     * day even if a rounded sunset falls on midnight. Keep the forecast's sunset as the
     * earliest end of light when its horizon differs from [SolarDay]'s.
     */
    fun civilDuskEpochMillis(coordinate: GeoCoordinate, sunsetEpochMillis: Long?): Long? =
        sunsetEpochMillis?.let { sunset ->
            SolarDay.containing(sunset - BEFORE_SUNSET_MILLIS, coordinate).civilDuskEpochMillis?.coerceAtLeast(sunset)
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
