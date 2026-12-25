package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Test

class WeatherDaylightAndForecastTest {
    @Test
    fun forecastDayMatchesTokyoMidnightWhenReadFromBerlin() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val day0 = ZonedDateTime.of(2025, 6, 20, 0, 0, 0, 0, tokyo).toInstant().toEpochMilli()
        val day1 = ZonedDateTime.of(2025, 6, 21, 0, 0, 0, 0, tokyo).toInstant().toEpochMilli()
        val day2 = ZonedDateTime.of(2025, 6, 22, 0, 0, 0, 0, tokyo).toInstant().toEpochMilli()
        val starts = listOf(day0, day1, day2)

        // Friday 18:00 Berlin == Saturday 01:00 Tokyo -> falls in day1 (Saturday), not day0 (Friday).
        val berlinFridayEvening = ZonedDateTime.of(2025, 6, 20, 18, 0, 0, 0, ZoneId.of("Europe/Berlin"))
            .toInstant()
            .toEpochMilli()

        assertThat(WeatherForecastDay.indexContaining(berlinFridayEvening, starts, tokyo)).isEqualTo(1)
    }

    @Test
    fun upcomingDaysAndHoursTrimElapsedEntriesAcrossMidnight() {
        val berlin = ZoneId.of("Europe/Berlin")
        val day0 = ZonedDateTime.of(2025, 6, 20, 0, 0, 0, 0, berlin).toInstant().toEpochMilli()
        val day1 = ZonedDateTime.of(2025, 6, 21, 0, 0, 0, 0, berlin).toInstant().toEpochMilli()
        val week = listOf(
            WeatherDaySummary(
                day0,
                WeatherIcon.CLEAR_DAY,
                20.0,
                10.0,
                0.0,
                day0 + 21_600_000L,
                day0 + 72_000_000L,
                day0 + 74_100_000L
            ),
            WeatherDaySummary(
                day1,
                WeatherIcon.RAIN,
                16.0,
                9.0,
                0.7,
                day1 + 21_600_000L,
                day1 + 72_000_000L,
                day1 + 74_100_000L
            )
        )
        val viewedAt0010 = day1 + 10L * 60L * 1_000L

        val upcoming = WeatherDaySummary.upcoming(week, asOfEpochMillis = viewedAt0010, zoneId = berlin)
        assertThat(upcoming).hasSize(1)
        assertThat(upcoming.first().epochMillis).isEqualTo(day1)

        // Today is the day the hiker looks, not the first day in the reading (day0).
        val today = WeatherDaySummary.today(upcoming, viewedAt0010, berlin)
        assertThat(today?.epochMillis).isEqualTo(day1)
        assertThat(today?.daylight?.sunsetEpochMillis).isEqualTo(day1 + 72_000_000L)

        // Hourly strip drops elapsed hours and identifies the hour in progress.
        val h0 = day1 - WeatherHourlyPolicy.HOUR_MILLIS
        val h1 = day1
        val h2 = day1 + WeatherHourlyPolicy.HOUR_MILLIS
        val hours = listOf(
            WeatherHourSummary(h0, WeatherIcon.CLEAR_NIGHT, 11.0, 0.0),
            WeatherHourSummary(h1, WeatherIcon.CLEAR_NIGHT, 10.0, 0.0),
            WeatherHourSummary(h2, WeatherIcon.CLEAR_NIGHT, 9.0, 0.2)
        )
        val upcomingHours = WeatherHourSummary.upcoming(hours, viewedAt0010)
        assertThat(upcomingHours.map { it.epochMillis }).containsExactly(h1, h2).inOrder()
        assertThat(upcomingHours[0].isInProgress(viewedAt0010)).isTrue()
        assertThat(upcomingHours[1].isInProgress(viewedAt0010)).isFalse()
    }

    @Test
    fun remainingLightRunsFromSunriseToDuskAndArcticHasNoDaylightTimes() {
        val daylight = WeatherDaylight(
            sunriseEpochMillis = 100_000L,
            sunsetEpochMillis = 500_000L,
            civilDuskEpochMillis = 600_000L,
            highTemperatureCelsius = 18.0,
            lowTemperatureCelsius = 8.0
        )
        assertThat(daylight.hasDaylightTimes).isTrue()
        assertThat(daylight.remainingLightSeconds(asOfEpochMillis = 99_999L)).isNull()
        assertThat(daylight.remainingLightSeconds(asOfEpochMillis = 100_000L)).isEqualTo(500L)
        assertThat(daylight.remainingLightSeconds(asOfEpochMillis = 480_000L)).isEqualTo(120L)
        assertThat(daylight.remainingLightSeconds(asOfEpochMillis = 600_000L)).isNull()
        assertThat(daylight.remainingLightSeconds(asOfEpochMillis = 650_000L)).isNull()

        val arctic = WeatherDaylight(highTemperatureCelsius = 12.0, lowTemperatureCelsius = 5.0)
        assertThat(arctic.hasDaylightTimes).isFalse()
        assertThat(arctic.remainingLightSeconds(asOfEpochMillis = 100_000L)).isNull()
    }

    @Test
    fun solarCivilDuskComputesRealisticOffsetInMidLatitudesAndReturnsNullInArcticSummer() {
        val sunset = ZonedDateTime.of(2026, 6, 21, 21, 14, 0, 0, ZoneId.of("Europe/Vienna"))
            .toInstant()
            .toEpochMilli()
        val dusk = SolarCivilDusk.civilDuskEpochMillis(GeoCoordinate(47.27, 11.39), sunset)
        assertThat(dusk).isNotNull()
        val offsetMinutes = (dusk!! - sunset) / 60_000L
        // Innsbruck's published 21:14 sunset and 21:55 civil dusk from SolarDayTest.
        assertThat(offsetMinutes).isWithin(1L).of(41L)

        // Tromsø at 69.65°N near summer solstice never dips 6° below horizon -> civil dusk is null.
        val arcticDusk = SolarCivilDusk.civilDuskEpochMillis(GeoCoordinate(69.65, 18.96), sunset)
        assertThat(arcticDusk).isNull()
    }
}
