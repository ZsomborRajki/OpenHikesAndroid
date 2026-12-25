package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import java.time.OffsetDateTime
import org.junit.Test

class OpenMeteoDuskTest {
    // Mawson, Antarctica, on the first evening after the light nights. USNO times in SolarDayTest.
    @Test
    fun aMissingGridPointUsesBothCoordinatesOfTheRequestForDuskAfterMidnight() {
        val forecast = forecast("2026-02-03T22:18+05:00")
        val expected = seconds("2026-02-04T00:45+05:00") * 1_000
        assertThat(forecast.daylight!!.civilDuskEpochMillis).isWithin(120_000L).of(expected)
        assertThat(forecast.days.single().civilDuskEpochMillis).isEqualTo(forecast.daylight!!.civilDuskEpochMillis)
    }

    @Test
    fun lightNeverEndsBeforeTheSunsetInTheForecast() {
        val late = "2026-02-04T00:48+05:00"
        val forecast = forecast(late)
        assertThat(forecast.daylight!!.civilDuskEpochMillis).isEqualTo(seconds(late) * 1_000)
    }

    private fun forecast(sunset: String) = OpenMeteoResponseDecoder.decode(
        """
        {
          "utc_offset_seconds": 18000,
          "current": {"time": ${seconds("2026-02-03T12:00+05:00")}, "temperature_2m": -2},
          "daily": {
            "time": [${seconds("2026-02-03T00:00+05:00")}],
            "sunrise": [${seconds("2026-02-03T04:00+05:00")}],
            "sunset": [${seconds(sunset)}],
            "temperature_2m_max": [1], "temperature_2m_min": [-5], "weather_code": [0]
          }
        }
        """.trimIndent(),
        fallbackCoordinate = GeoCoordinate(-67.60, 62.87)
    )

    private fun seconds(instant: String) = OffsetDateTime.parse(instant).toEpochSecond()
}
