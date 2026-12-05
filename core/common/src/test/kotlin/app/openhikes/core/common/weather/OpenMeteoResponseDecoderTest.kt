package app.openhikes.core.common.weather

import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherDailyPolicy
import app.openhikes.core.model.WeatherHourlyPolicy
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherUvCategory
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenMeteoResponseDecoderTest {
    @Test
    fun decodesFullOpenMeteoPayloadIntoSnapshotWithHoursDaysDaylightAndUnavailableAlerts() {
        val currentSec = 1_750_000_000L // 2025-06-15T15:06:40Z
        val dayStartSec = 1_749_938_400L // 2025-06-15T00:00:00+02:00 (Europe/Berlin)
        val firstSunriseSec = dayStartSec + 18_600L
        val firstSunsetSec = dayStartSec + 76_200L
        val snapshot = OpenMeteoResponseDecoder.decode(fullOpenMeteoPayload(currentSec, dayStartSec))

        assertThat(snapshot.icon).isEqualTo(WeatherIcon.PARTLY_CLOUDY_DAY)
        assertThat(snapshot.conditionCode).isEqualTo(WeatherConditionCode.PARTLY_CLOUDY)
        assertThat(snapshot.temperatureCelsius).isWithin(1e-6).of(12.4)
        assertThat(snapshot.forecastTimeZoneId).isEqualTo("Europe/Berlin")
        assertThat(snapshot.alerts).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(snapshot.conditions.apparentTemperatureCelsius).isWithin(1e-6).of(10.5)
        assertThat(snapshot.conditions.dewPointCelsius).isWithin(1e-6).of(6.0)
        assertThat(snapshot.conditions.humidityFraction).isWithin(1e-6).of(0.72)
        assertThat(snapshot.conditions.visibilityMeters).isWithin(1e-6).of(14_000.0)
        assertThat(snapshot.conditions.uvIndex.value).isEqualTo(4)
        assertThat(snapshot.conditions.uvIndex.category).isEqualTo(WeatherUvCategory.MODERATE)
        assertThat(snapshot.conditions.wind.gustMetersPerSecond).isWithin(1e-6).of(6.2)

        assertThat(snapshot.hourly).hasSize(WeatherHourlyPolicy.HORIZON)
        assertThat(snapshot.days).hasSize(WeatherDailyPolicy.HORIZON)
        assertThat(snapshot.daylight).isNotNull()
        assertThat(snapshot.daylight!!.sunriseEpochMillis).isEqualTo(firstSunriseSec * 1_000L)
        assertThat(snapshot.daylight!!.civilDuskEpochMillis).isGreaterThan(firstSunsetSec * 1_000L)
    }

    private fun fullOpenMeteoPayload(currentSec: Long, dayStartSec: Long): String {
        val hourlyTimes = (0 until 16).map { currentSec - 3600L + it * 3600L }
        val hourlyTemps = (0 until 16).map { 10.0 + it }
        val hourlyDew = (0 until 16).map { 6.0 }
        val hourlyPop = (0 until 16).map { if (it == 3) 65.0 else 0.0 }
        val hourlyCodes = (0 until 16).map { if (it == 3) 61 else 2 }
        val hourlyVis = (0 until 16).map { 14_000.0 }
        val hourlyUv = (0 until 16).map { 4.2 }
        val hourlyIsDay = (0 until 16).map { 1 }
        val dailyTimes = (0 until 8).map { dayStartSec + it * 86_400L }
        val dailyCodes = (0 until 8).map { if (it == 2) 63 else 1 }
        val dailyMax = (0 until 8).map { 18.0 + it }
        val dailyMin = (0 until 8).map { 8.0 + it }
        val dailySunrise = (0 until 8).map { dayStartSec + it * 86_400L + 18_600L }
        val dailySunset = (0 until 8).map { dayStartSec + it * 86_400L + 76_200L }
        val dailyPop = (0 until 8).map { if (it == 2) 75.0 else 10.0 }
        return """
            {
              "latitude": 47.674,
              "longitude": 13.019,
              "timezone": "Europe/Berlin",
              "utc_offset_seconds": 7200,
              "current": {
                "time": $currentSec,
                "temperature_2m": 12.4,
                "relative_humidity_2m": 72.0,
                "apparent_temperature": 10.5,
                "is_day": 1,
                "precipitation": 0.4,
                "weather_code": 2,
                "cloud_cover": 45.0,
                "pressure_msl": 1013.2,
                "wind_speed_10m": 3.8,
                "wind_direction_10m": 315.0,
                "wind_gusts_10m": 6.2
              },
              "hourly": {
                "time": $hourlyTimes,
                "temperature_2m": $hourlyTemps,
                "dew_point_2m": $hourlyDew,
                "precipitation_probability": $hourlyPop,
                "weather_code": $hourlyCodes,
                "visibility": $hourlyVis,
                "uv_index": $hourlyUv,
                "is_day": $hourlyIsDay
              },
              "daily": {
                "time": $dailyTimes,
                "weather_code": $dailyCodes,
                "temperature_2m_max": $dailyMax,
                "temperature_2m_min": $dailyMin,
                "sunrise": $dailySunrise,
                "sunset": $dailySunset,
                "precipitation_probability_max": $dailyPop
              }
            }
        """.trimIndent()
    }

    @Test
    fun omitsWindGustWhenNotAboveSustainedSpeedAndHandlesNullPolarSunriseSunset() {
        val currentSec = 1_750_000_000L
        val payload = """
            {
              "latitude": 69.65,
              "longitude": 18.96,
              "timezone": "Europe/Oslo",
              "current": {
                "time": $currentSec,
                "temperature_2m": 9.0,
                "relative_humidity_2m": 60.0,
                "is_day": 1,
                "weather_code": 0,
                "wind_speed_10m": 3.0,
                "wind_direction_10m": 180.0,
                "wind_gusts_10m": 3.1
              },
              "daily": {
                "time": [$currentSec],
                "weather_code": [0],
                "temperature_2m_max": [11.0],
                "temperature_2m_min": [6.0],
                "sunrise": [null],
                "sunset": [null],
                "precipitation_probability_max": [0.0]
              }
            }
        """.trimIndent()

        val snapshot = OpenMeteoResponseDecoder.decode(payload)
        assertThat(snapshot.conditions.wind.gustMetersPerSecond).isNull()
        assertThat(snapshot.daylight).isNotNull()
        assertThat(snapshot.daylight!!.hasDaylightTimes).isFalse()
        assertThat(snapshot.daylight!!.civilDuskEpochMillis).isNull()
    }
}
