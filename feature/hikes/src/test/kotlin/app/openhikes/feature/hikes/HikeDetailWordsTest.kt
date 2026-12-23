package app.openhikes.feature.hikes

import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
import org.junit.Test

class HikeDetailWordsTest {
    // Thursday, January 1, 2026, 12:00 UTC.
    private val noon = 1_767_268_800_000L

    // Two days before the line's own clock, so that a day read from the wrong place shows.
    private val hikeDate = noon - 48 * HOUR

    @Test
    fun aHikeWithinOneDayIsItsDayAndItsTwoTimes() {
        assertThat(whenHiked(noon, noon + 45 * MINUTE)).isEqualTo("Jan 1, 2026, 12:00 PM – 12:45 PM")
    }

    @Test
    fun aHikePastMidnightNamesBothDays() {
        assertThat(whenHiked(noon + 11 * HOUR, noon + 13 * HOUR))
            .isEqualTo("Jan 1, 2026, 11:00 PM – Jan 2, 2026, 1:00 AM")
    }

    @Test
    fun aClockThatRunsAgainstThePointsIsStillReadInItsOwnOrder() {
        assertThat(whenHiked(noon + 45 * MINUTE, noon)).isEqualTo("Jan 1, 2026, 12:00 PM – 12:45 PM")
        assertThat(whenHiked(noon + 13 * HOUR, noon + 11 * HOUR))
            .isEqualTo("Jan 1, 2026, 11:00 PM – Jan 2, 2026, 1:00 AM")
    }

    @Test
    fun aSingleMomentIsTheDayAndThatMoment() {
        assertThat(whenHiked(noon, null)).isEqualTo("Jan 1, 2026, 12:00 PM")
    }

    @Test
    fun aLineWithNoClockIsTheHikesDayAlone() {
        assertThat(whenHiked(null, null)).isEqualTo("Dec 30, 2025")
    }

    @Test
    fun aLineNotReadYetIsTheHikesDayAlone() {
        val words = HikeDetailWords.whenHiked(hikeDate, statistics = null, Locale.US, utc, is24Hour = false)

        assertThat(words).isEqualTo("Dec 30, 2025")
    }

    private fun whenHiked(startEpochMillis: Long?, endEpochMillis: Long?): String {
        val route = listOf(
            RouteCoordinate(47.718, 12.830, timestampEpochMillis = startEpochMillis),
            RouteCoordinate(47.722, 12.835, timestampEpochMillis = endEpochMillis)
        )
        return HikeDetailWords.whenHiked(
            dateEpochMillis = hikeDate,
            statistics = HikeRouteStatistics.from(distanceMeters = 580.0, route = route),
            locale = Locale.US,
            zoneId = utc,
            is24Hour = false
        ).replace('\u202F', ' ') // The JDK's US times put a narrow no-break space before "PM".
    }

    private companion object {
        val utc: ZoneId = ZoneId.of("UTC")
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
