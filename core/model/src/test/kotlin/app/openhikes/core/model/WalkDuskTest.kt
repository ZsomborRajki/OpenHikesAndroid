package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.OffsetDateTime
import java.util.TimeZone
import org.junit.Test

/** The dusks are the U.S. Naval Observatory's, as in [SolarDayTest]. */
class WalkDuskTest {
    private val innsbruck = GeoCoordinate(47.27, 11.39)
    private val afternoon = "2026-10-24T15:00+02:00".toMillis()
    private val tonight = "2026-10-24T18:42+02:00".toMillis()

    @Test
    fun aForecastForTheDayIsTakenAsItIs() {
        for (shiftMinutes in listOf(-10L, 0L, 10L)) {
            val said = tonight + shiftMinutes * MINUTE_MILLIS
            assertThat(WalkDusk.epochMillis(innsbruck, said, afternoon)).isEqualTo(said)
            // Also once it is over, so that the walk hears nothing more of it.
            assertThat(WalkDusk.epochMillis(innsbruck, said, said + MINUTE_MILLIS)).isEqualTo(said)
        }
        assertThat(WalkDusk.epochMillis(coordinate = null, tonight, afternoon)).isEqualTo(tonight)
    }

    @Test
    fun withoutAForecastForTheDayThePhoneWorksItOut() {
        val another = listOf(null, tonight - DAY_MILLIS, tonight + DAY_MILLIS)
        for (forecast in another) {
            val dusk = checkNotNull(WalkDusk.epochMillis(innsbruck, forecast, afternoon))
            assertThat(dusk).isWithin(MINUTE_MILLIS).of(tonight)
        }
        assertThat(WalkDusk.epochMillis(coordinate = null, null, afternoon)).isNull()
    }

    /** So the time does not move when a forecast arrives, or the walk leaves the one it had behind. */
    @Test
    fun inTheMiddleLatitudesItIsTheDuskTheForecastGivesToTheMinute() {
        for (latitude in -55..55 step 5) {
            val coordinate = GeoCoordinate(latitude.toDouble(), 11.39)
            for (day in 0L until 365L) {
                val noon = afternoon + day * DAY_MILLIS
                val sunset = SolarDay.containing(noon, coordinate).sunsetEpochMillis
                val forecast = checkNotNull(SolarCivilDusk.civilDuskEpochMillis(coordinate.latitude, sunset))
                assertThat(checkNotNull(WalkDusk.epochMillis(coordinate, null, noon)))
                    .isWithin(MINUTE_MILLIS)
                    .of(forecast)
            }
        }
    }

    /** Open-Meteo gives no sunset in the polar night, though there is light to walk by around noon. */
    @Test
    fun inThePolarNightTheLightAroundNoonHasItsDuskAndTheMidnightSunHasNone() {
        val tromso = GeoCoordinate(69.65, 18.96)
        val december = checkNotNull(WalkDusk.epochMillis(tromso, null, "2026-12-21T11:00+01:00".toMillis()))
        assertThat(december).isWithin(MINUTE_MILLIS).of("2026-12-21T13:53+01:00".toMillis())

        assertThat(WalkDusk.epochMillis(tromso, null, "2026-06-21T22:00+02:00".toMillis())).isNull()
    }

    /** From dusk through the night that ends summer time, into the next day. */
    @Test
    fun aWalkThroughTheNightHearsOfNoDuskUntilOneIsAheadOfItAgain() {
        var now = tonight + MINUTE_MILLIS
        val sunrise = "2026-10-25T06:47+01:00".toMillis()
        while (now < sunrise) {
            val dusk = WalkDusk.epochMillis(innsbruck, null, now)
            val finish = now + Duration.ofHours(5).toMillis()
            assertThat(DuskWatch.endsAfterDusk(finish, dusk, now)).isFalse()
            now += Duration.ofMinutes(10).toMillis()
        }

        val nextMorning = "2026-10-25T09:00+01:00".toMillis()
        val nextDusk = checkNotNull(WalkDusk.epochMillis(innsbruck, null, nextMorning))
        assertThat(nextDusk).isWithin(MINUTE_MILLIS).of("2026-10-25T17:41+01:00".toMillis())
        assertThat(DuskWatch.endsAfterDusk(nextDusk + MINUTE_MILLIS, nextDusk, nextMorning)).isTrue()
    }

    /** At 23:00 a walk of a day and more ends after tomorrow's dusk, which is not the one it is dark from now. */
    @Test
    fun anEveningAfterDuskNeverNamesTheNextDaysDusk() {
        val late = "2026-10-24T23:00+02:00".toMillis()
        val dusk = checkNotNull(WalkDusk.epochMillis(innsbruck, null, late))

        assertThat(dusk).isLessThan(late)
        assertThat(DuskWatch.endsAfterDusk(late + 2L * DAY_MILLIS, dusk, late)).isFalse()
    }

    @Test
    fun thePhonesTimeZoneChangesNothing() {
        val before = TimeZone.getDefault()
        try {
            val dusks = listOf("Europe/Vienna", "Pacific/Kiritimati", "Pacific/Pago_Pago").map { zone ->
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                WalkDusk.epochMillis(innsbruck, null, afternoon)
            }
            assertThat(dusks.toSet()).hasSize(1)
        } finally {
            TimeZone.setDefault(before)
        }
    }

    private fun String.toMillis(): Long = OffsetDateTime.parse(this).toInstant().toEpochMilli()

    private companion object {
        const val MINUTE_MILLIS = 60_000L
        const val DAY_MILLIS = 86_400_000L
    }
}
