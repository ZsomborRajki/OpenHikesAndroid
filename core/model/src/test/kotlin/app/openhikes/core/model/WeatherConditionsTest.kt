package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherConditionsTest {
    @Test
    fun wmoCodesMapToExpectedConditionsAndDayNightIcons() {
        assertThat(WeatherConditionCode.fromWmoCode(0)).isEqualTo(WeatherConditionCode.CLEAR_SKY)
        assertThat(WeatherConditionCode.CLEAR_SKY.icon(isDay = true)).isEqualTo(WeatherIcon.CLEAR_DAY)
        assertThat(WeatherConditionCode.CLEAR_SKY.icon(isDay = false)).isEqualTo(WeatherIcon.CLEAR_NIGHT)
        assertThat(WeatherConditionCode.fromWmoCode(2)?.icon(isDay = true)).isEqualTo(WeatherIcon.PARTLY_CLOUDY_DAY)
        assertThat(WeatherConditionCode.fromWmoCode(2)?.icon(isDay = false)).isEqualTo(WeatherIcon.PARTLY_CLOUDY_NIGHT)
        assertThat(WeatherConditionCode.fromWmoCode(63)?.icon(isDay = true)).isEqualTo(WeatherIcon.RAIN)
        assertThat(WeatherConditionCode.fromWmoCode(75)?.icon(isDay = false)).isEqualTo(WeatherIcon.SNOW)
        assertThat(WeatherConditionCode.fromWmoCode(95)?.icon(isDay = true)).isEqualTo(WeatherIcon.STORM)
        assertThat(WeatherConditionCode.fromWmoCode(999)).isNull()
        assertThat(WeatherConditionCode.fromWmoCode(null)).isNull()
        assertThat(WeatherWind().hasAnyMeasurement).isFalse()
        assertThat(WeatherWind(speedMetersPerSecond = 0.0).hasAnyMeasurement).isTrue()
    }

    @Test
    fun uvIndexBandsAndScaleFractionClampAtEleven() {
        assertThat(WeatherUvCategory.fromIndex(0)).isEqualTo(WeatherUvCategory.LOW)
        assertThat(WeatherUvCategory.fromIndex(2)).isEqualTo(WeatherUvCategory.LOW)
        assertThat(WeatherUvCategory.fromIndex(3)).isEqualTo(WeatherUvCategory.MODERATE)
        assertThat(WeatherUvCategory.fromIndex(6)).isEqualTo(WeatherUvCategory.HIGH)
        assertThat(WeatherUvCategory.fromIndex(8)).isEqualTo(WeatherUvCategory.VERY_HIGH)
        assertThat(WeatherUvCategory.fromIndex(11)).isEqualTo(WeatherUvCategory.EXTREME)
        assertThat(WeatherUvIndex(-2).scaleFraction).isWithin(1e-6).of(0.0)
        assertThat(WeatherUvIndex(11).scaleFraction).isWithin(1e-6).of(1.0)
        assertThat(WeatherUvIndex(15).scaleFraction).isWithin(1e-6).of(1.0)
    }

    @Test
    fun weatherFeelUsesOneDegreeCelsiusThreshold() {
        assertThat(WeatherFeel.from(apparentCelsius = 9.0, actualCelsius = 10.0)).isEqualTo(WeatherFeel.COLDER)
        assertThat(WeatherFeel.from(apparentCelsius = 9.1, actualCelsius = 10.0)).isEqualTo(WeatherFeel.SIMILAR)
        assertThat(WeatherFeel.from(apparentCelsius = 10.9, actualCelsius = 10.0)).isEqualTo(WeatherFeel.SIMILAR)
        assertThat(WeatherFeel.from(apparentCelsius = 11.0, actualCelsius = 10.0)).isEqualTo(WeatherFeel.WARMER)
    }

    @Test
    fun snapshotClampsNegativeAgeAndMarksStaleAtTwoFreshnessIntervals() {
        val capturedAt = 1_000_000_000L
        val snapshot = WeatherSnapshot(
            icon = WeatherIcon.CLEAR_DAY,
            temperatureCelsius = 14.0,
            conditionCode = WeatherConditionCode.CLEAR_SKY,
            isDaylight = true,
            capturedAtEpochMillis = capturedAt,
            conditions = WeatherConditions(
                apparentTemperatureCelsius = 14.0,
                dewPointCelsius = 6.0,
                humidityFraction = 0.5,
                cloudCoverFraction = 0.1,
                pressureHpa = 1015.0,
                uvIndex = WeatherUvIndex(4),
                visibilityMeters = 10_000.0,
                precipitationMmPerHour = 0.0,
                wind = WeatherWind(speedMetersPerSecond = 2.0, directionDegrees = 90.0)
            )
        )
        assertThat(snapshot.ageSeconds(capturedAt - 5_000L)).isEqualTo(0L)
        assertThat(snapshot.isStale(capturedAt + 29L * 60L * 1_000L)).isFalse()
        assertThat(snapshot.isStale(capturedAt + 30L * 60L * 1_000L)).isTrue()
    }
}
