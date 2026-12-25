package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.OffsetDateTime
import org.junit.Test

/**
 * [SolarDay] against sunsets and ends of civil twilight published by the U.S. Naval Observatory, read
 * on December 24, 2026 from its *Complete Sun and Moon Data for One Day* service, with the coordinates,
 * dates, and offsets below (https://aa.usno.navy.mil/api/rstt/oneday?date=2026-06-21&coords=47.27,11.39&tz=2).
 * It gives whole minutes.
 */
class SolarDayTest {
    /** Times by the clock of the place, [offset] ahead of UTC. One before six is after midnight. */
    private class Published(
        val place: String,
        latitude: Double,
        longitude: Double,
        val date: String,
        val offset: String,
        val sunset: String?,
        val civilDusk: String?
    ) {
        val coordinate = GeoCoordinate(latitude, longitude)
        val noonEpochMillis = "${date}T12:00$offset".toMillis()

        fun eveningEpochMillis(time: String): Long =
            "${date}T$time$offset".toMillis().let { if (time < "06:00") it + 24L * HOUR_MILLIS else it }
    }

    private val published = listOf(
        // Middle latitudes, both hemispheres, at both solstices and near an equinox.
        Published("Innsbruck", 47.27, 11.39, "2026-06-21", "+02:00", sunset = "21:14", civilDusk = "21:55"),
        Published("Innsbruck", 47.27, 11.39, "2026-12-21", "+01:00", sunset = "16:27", civilDusk = "17:02"),
        Published("Boulder", 40.01, -105.27, "2026-03-20", "-06:00", sunset = "19:13", civilDusk = "19:40"),
        Published("Queenstown", -45.03, 168.66, "2026-12-21", "+13:00", sunset = "21:32", civilDusk = "22:09"),
        Published("Queenstown", -45.03, 168.66, "2026-06-21", "+12:00", sunset = "17:10", civilDusk = "17:44"),
        // The last day of summer time and the first of winter time.
        Published("Innsbruck", 47.27, 11.39, "2026-10-24", "+02:00", sunset = "18:11", civilDusk = "18:42"),
        Published("Innsbruck", 47.27, 11.39, "2026-10-25", "+01:00", sunset = "17:09", civilDusk = "17:41"),
        // By the equator, in spring and when the sundial is furthest ahead of the clock.
        Published("Quito", -0.18, -78.47, "2026-03-20", "-05:00", sunset = "18:25", civilDusk = "18:45"),
        Published("Quito", -0.18, -78.47, "2026-11-03", "-05:00", sunset = "18:01", civilDusk = "18:23"),
        // Light until after midnight.
        Published("Helsinki", 60.17, 24.94, "2026-06-21", "+03:00", sunset = "22:50", civilDusk = "00:42"),
        // Above the polar circle: midnight sun, polar night with some light at noon and with none, and spring.
        Published("Tromsø", 69.65, 18.96, "2026-06-21", "+02:00", sunset = null, civilDusk = null),
        Published("Tromsø", 69.65, 18.96, "2026-12-21", "+01:00", sunset = null, civilDusk = "13:53"),
        Published("Longyearbyen", 78.22, 15.64, "2026-12-21", "+01:00", sunset = null, civilDusk = null),
        Published("Tromsø", 69.65, 18.96, "2026-03-20", "+01:00", sunset = "18:01", civilDusk = "19:02"),
        // Both sides of the 180th meridian, and places whose calendar is not the one of their side.
        Published("Taveuni, west", -16.8, 179.99, "2026-06-21", "+12:00", sunset = "17:36", civilDusk = "17:59"),
        Published("Taveuni, east", -16.8, -179.99, "2026-06-21", "+12:00", sunset = "17:35", civilDusk = "17:59"),
        Published("Suva", -18.14, 178.44, "2026-12-21", "+12:00", sunset = "18:41", civilDusk = "19:05"),
        Published("Apia", -13.83, -171.77, "2026-12-21", "+13:00", sunset = "18:53", civilDusk = "19:17"),
        Published("Waitangi", -43.95, -176.55, "2026-02-14", "+13:45", sunset = "20:42", civilDusk = "21:12"),
        Published("Adak", 51.88, -176.65, "2026-09-22", "-09:00", sunset = "20:44", civilDusk = "21:17")
    )

    /**
     * The evenings on either side of the change: the last to get dark before the light nights and the first
     * after them, the same for the midnight sun, and noon at the ends of the polar night.
     */
    private val publishedAtTheTurn = listOf(
        Published("Abisko", 68.35, 18.83, "2026-05-02", "+02:00", sunset = "21:53", civilDusk = "00:24"),
        Published("Abisko", 68.35, 18.83, "2026-05-03", "+02:00", sunset = "21:58", civilDusk = null),
        Published("Abisko", 68.35, 18.83, "2026-08-08", "+02:00", sunset = "22:08", civilDusk = null),
        Published("Abisko", 68.35, 18.83, "2026-08-09", "+02:00", sunset = "22:04", civilDusk = "00:40"),
        Published("Tromsø", 69.65, 18.96, "2026-05-17", "+02:00", sunset = "00:28", civilDusk = null),
        Published("Tromsø", 69.65, 18.96, "2026-05-18", "+02:00", sunset = null, civilDusk = null),
        Published("Tromsø", 69.65, 18.96, "2026-07-24", "+02:00", sunset = null, civilDusk = null),
        Published("Tromsø", 69.65, 18.96, "2026-07-25", "+02:00", sunset = "00:36", civilDusk = null),
        Published("Tromsø", 69.65, 18.96, "2026-11-27", "+01:00", sunset = "11:42", civilDusk = "14:27"),
        Published("Tromsø", 69.65, 18.96, "2026-11-28", "+01:00", sunset = null, civilDusk = "14:24"),
        Published("Tromsø", 69.65, 18.96, "2026-01-14", "+01:00", sunset = null, civilDusk = "14:47"),
        Published("Tromsø", 69.65, 18.96, "2026-01-15", "+01:00", sunset = "12:19", civilDusk = "14:51"),
        Published("Longyearbyen", 78.22, 15.64, "2026-11-12", "+01:00", sunset = null, civilDusk = "11:55"),
        Published("Longyearbyen", 78.22, 15.64, "2026-11-13", "+01:00", sunset = null, civilDusk = null),
        Published("Longyearbyen", 78.22, 15.64, "2026-01-29", "+01:00", sunset = null, civilDusk = null),
        Published("Longyearbyen", 78.22, 15.64, "2026-01-30", "+01:00", sunset = null, civilDusk = "12:54"),
        Published("Mawson", -67.60, 62.87, "2026-11-06", "+05:00", sunset = "21:43", civilDusk = "23:57"),
        Published("Mawson", -67.60, 62.87, "2026-11-07", "+05:00", sunset = "21:48", civilDusk = null),
        Published("Mawson", -67.60, 62.87, "2026-02-02", "+05:00", sunset = "22:22", civilDusk = null),
        Published("Mawson", -67.60, 62.87, "2026-02-03", "+05:00", sunset = "22:18", civilDusk = "00:45"),
        Published("Mawson", -67.60, 62.87, "2026-11-28", "+05:00", sunset = "00:08", civilDusk = null),
        Published("Mawson", -67.60, 62.87, "2026-11-29", "+05:00", sunset = null, civilDusk = null),
        Published("Mawson", -67.60, 62.87, "2026-01-11", "+05:00", sunset = null, civilDusk = null),
        Published("Mawson", -67.60, 62.87, "2026-01-12", "+05:00", sunset = "00:46", civilDusk = null)
    )

    @Test
    fun agreesWithPublishedSunsetsAndCivilDusksToTheMinute() {
        assertAgrees(published, withinMillis = MINUTE_MILLIS)
    }

    /** The sun only skims the line then: a hundredth of a degree is worth two minutes. */
    @Test
    fun agreesOnTheFirstAndLastEveningsOfLightNightsMidnightSunAndPolarNight() {
        assertAgrees(publishedAtTheTurn, withinMillis = 2L * MINUTE_MILLIS)
    }

    /** With no gap before the sun's midnight, which a search from the sun's place at noon would leave. */
    @Test
    fun furtherFromTheEquatorDuskComesLaterUntilItReachesMidnight() {
        for ((date, side) in listOf("2026-08-09" to 1, "2026-05-02" to 1, "2026-02-03" to -1, "2026-11-06" to -1)) {
            var last: SolarDay? = null
            var isLightAllNight = false
            for (hundredths in 5_500..7_500) {
                val coordinate = GeoCoordinate(side * hundredths / 100.0, 0.0)
                val day = SolarDay.containing("${date}T12:00Z".toMillis(), coordinate)
                val dusk = day.civilDuskEpochMillis
                val before = last?.civilDuskEpochMillis
                if (dusk == null) {
                    isLightAllNight = true
                } else {
                    assertThat(isLightAllNight).isFalse()
                    if (before != null) assertThat(dusk).isGreaterThan(before)
                    last = day
                }
            }
            assertThat(isLightAllNight).isTrue()
            val latest = checkNotNull(last)
            assertThat(latest.midnightEpochMillis - checkNotNull(latest.civilDuskEpochMillis))
                .isLessThan(10L * MINUTE_MILLIS)
        }
    }

    /** Sunsets of `api.open-meteo.com/v1/forecast` for December 24, 2026, asked that day as the app asks. */
    @Test
    fun agreesWithTheForecastsOwnSunsetAndTheDuskTakenFromIt() {
        val forecastSunsets = mapOf(
            GeoCoordinate(47.27, 11.39) to 1_798_126_107L,
            GeoCoordinate(40.01, -105.27) to 1_798_155_649L,
            GeoCoordinate(-45.03, 168.66) to 1_798_101_195L,
            GeoCoordinate(-0.18, -78.47) to 1_798_154_263L,
            GeoCoordinate(60.17, 24.94) to 1_798_118_079L,
            GeoCoordinate(-13.83, -171.77) to 1_798_091_702L,
            GeoCoordinate(-18.14, 178.44) to 1_798_094_533L
        )
        for ((coordinate, sunsetSeconds) in forecastSunsets) {
            val sunset = sunsetSeconds * 1_000L
            val computed = SolarDay.containing(sunset - 3L * HOUR_MILLIS, coordinate)
            assertSameMinute("sunset at $coordinate", computed.sunsetEpochMillis, sunset)
            assertSameMinute(
                "civil dusk at $coordinate",
                computed.civilDuskEpochMillis,
                SolarCivilDusk.civilDuskEpochMillis(coordinate, sunset)
            )
        }
    }

    @Test
    fun tonightLastsUntilTheSunsMidnightNotTheClocks() {
        val helsinki = GeoCoordinate(60.17, 24.94)

        // By the clock it is June 22 already, and the light still goes tonight, at 00:42.
        val beforeDusk = SolarDay.containing("2026-06-22T00:30+03:00".toMillis(), helsinki)
        assertSameMinute("tonight", beforeDusk.civilDuskEpochMillis, "2026-06-22T00:42+03:00".toMillis())

        // The sun is lowest at 01:22: until then it is the same night, afterwards the next one's day.
        val stillTonight = SolarDay.containing("2026-06-22T01:15+03:00".toMillis(), helsinki)
        assertThat(stillTonight.civilDuskEpochMillis).isEqualTo(beforeDusk.civilDuskEpochMillis)
        val nextDay = SolarDay.containing("2026-06-22T01:30+03:00".toMillis(), helsinki)
        assertSameMinute("the next night", nextDay.civilDuskEpochMillis, "2026-06-23T00:42+03:00".toMillis())
    }

    @Test
    fun everyMomentOfAYearFallsInOneDayWhoseDuskIsInItsSecondHalf() {
        val places = listOf(
            0.0 to 0.0,
            47.27 to 11.39,
            69.65 to 18.96,
            -45.03 to 180.0,
            -13.83 to -180.0,
            51.88 to -176.65
        )
        val start = "2026-01-01T00:00Z".toMillis()
        for ((latitude, longitude) in places) {
            val coordinate = GeoCoordinate(latitude, longitude)
            var last = SolarDay.containing(start, coordinate)
            for (hour in 1L..HOURS_IN_A_YEAR) {
                val now = start + hour * HOUR_MILLIS
                val day = SolarDay.containing(now, coordinate)
                assertThat(now in day).isTrue()
                val passed = day.noonEpochMillis - last.noonEpochMillis
                if (passed != 0L) assertThat(passed).isWithin(MINUTE_MILLIS).of(24L * HOUR_MILLIS)
                day.civilDuskEpochMillis?.let { dusk ->
                    assertThat(dusk).isGreaterThan(day.noonEpochMillis)
                    assertThat(dusk in day).isTrue()
                }
                last = day
            }
        }
    }

    @Test
    fun thePolesHaveNoSunsetToTell() {
        for (latitude in listOf(90.0, -90.0)) {
            val day = SolarDay.containing("2026-06-21T12:00Z".toMillis(), GeoCoordinate(latitude, 0.0))
            assertThat(day.sunsetEpochMillis).isNull()
            assertThat(day.civilDuskEpochMillis).isNull()
        }
    }

    private fun assertAgrees(days: List<Published>, withinMillis: Long) {
        for (day in days) {
            val computed = SolarDay.containing(day.noonEpochMillis, day.coordinate)
            val named = "${day.place}, ${day.date}"
            val sunset = day.sunset?.let(day::eveningEpochMillis)
            val dusk = day.civilDusk?.let(day::eveningEpochMillis)
            assertClose("sunset in $named", computed.sunsetEpochMillis, sunset, withinMillis)
            assertClose("civil dusk in $named", computed.civilDuskEpochMillis, dusk, withinMillis)
            if (sunset != null) {
                val forecast = SolarCivilDusk.civilDuskEpochMillis(day.coordinate, sunset)
                assertClose("forecast dusk in $named", forecast, dusk, withinMillis)
            }
        }
    }

    private fun assertSameMinute(what: String, computed: Long?, published: Long?) =
        assertClose(what, computed, published, MINUTE_MILLIS)

    private fun assertClose(what: String, computed: Long?, published: Long?, withinMillis: Long) {
        if (published == null) {
            assertWithMessage(what).that(computed).isNull()
        } else {
            assertWithMessage(what).that(computed).isNotNull()
            assertWithMessage(what).that(checkNotNull(computed)).isWithin(withinMillis).of(published)
        }
    }

    private companion object {
        const val MINUTE_MILLIS = 60_000L
        const val HOUR_MILLIS = 3_600_000L
        const val HOURS_IN_A_YEAR = 365L * 24L

        fun String.toMillis(): Long = OffsetDateTime.parse(this).toInstant().toEpochMilli()
    }
}
