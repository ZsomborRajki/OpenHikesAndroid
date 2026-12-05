package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherReadingCodecTest {
    private val sampleSnapshot = WeatherSnapshot(
        icon = WeatherIcon.RAIN,
        temperatureCelsius = 11.5,
        conditionCode = WeatherConditionCode.RAIN,
        isDaylight = true,
        capturedAtEpochMillis = 1_750_000_000_000L,
        conditions = WeatherConditions(
            apparentTemperatureCelsius = 9.5,
            dewPointCelsius = 8.0,
            humidityFraction = 0.85,
            cloudCoverFraction = 0.9,
            pressureHpa = 1004.5,
            uvIndex = WeatherUvIndex(2, WeatherUvCategory.LOW),
            visibilityMeters = 7_500.0,
            precipitationMmPerHour = 2.4,
            wind = WeatherWind(speedMetersPerSecond = 5.0, directionDegrees = 270.0, gustMetersPerSecond = 8.5)
        ),
        hourly = listOf(
            WeatherHourSummary(1_750_000_000_000L, WeatherIcon.RAIN, 11.5, 0.8)
        ),
        days = listOf(
            WeatherDaySummary(
                epochMillis = 1_749_938_400_000L,
                icon = WeatherIcon.RAIN,
                highTemperatureCelsius = 14.0,
                lowTemperatureCelsius = 8.0,
                precipitationChance = 0.8,
                sunriseEpochMillis = 1_749_957_000_000L,
                sunsetEpochMillis = 1_750_014_600_000L,
                civilDuskEpochMillis = 1_750_016_700_000L
            )
        ),
        daylight = WeatherDaylight(
            sunriseEpochMillis = 1_749_957_000_000L,
            sunsetEpochMillis = 1_750_014_600_000L,
            civilDuskEpochMillis = 1_750_016_700_000L,
            highTemperatureCelsius = 14.0,
            lowTemperatureCelsius = 8.0
        ),
        alerts = WeatherAlerts.Active(
            listOf(
                WeatherAlertSummary(
                    id = "w-1",
                    summary = "Heavy Rain Warning",
                    severity = WeatherAlertSeverity.SEVERE,
                    detailsUrl = "https://open-meteo.com",
                    source = "DWD"
                )
            )
        ),
        forecastTimeZoneId = "Europe/Berlin"
    )

    @Test
    fun roundTripsMePlaceAndTrailSubjectsAndAllAlertStates() {
        val subjects = listOf(
            WeatherSubject.Me(GeoCoordinate(47.674, 13.019)),
            WeatherSubject.Place(GeoCoordinate(47.4979, 19.0402), "Budapest"),
            WeatherSubject.Trail(GeoCoordinate(47.674, 13.019), HikeId("hike-42"), "Thumsee Loop")
        )
        val alertStates = listOf(sampleSnapshot.alerts, WeatherAlerts.Clear, WeatherAlerts.Unavailable, null)

        for (subject in subjects) {
            for (alerts in alertStates) {
                val original = StoredWeatherReading(sampleSnapshot.copy(alerts = alerts), subject)
                val encoded = WeatherReadingCodec.encode(original)
                val decoded = WeatherReadingCodec.decode(encoded)
                assertThat(decoded).isEqualTo(original)
            }
        }
    }

    @Test
    fun rejectsMalformedOrIncompletePayloadsCleanly() {
        assertThat(WeatherReadingCodec.decode("not-json")).isNull()
        assertThat(WeatherReadingCodec.decode("""{"iconKey":"clear_day"}""")).isNull()
    }
}
