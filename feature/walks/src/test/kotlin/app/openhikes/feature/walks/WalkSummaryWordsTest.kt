package app.openhikes.feature.walks

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
import org.junit.Test

class WalkSummaryWordsTest {
    private val utc = ZoneId.of("UTC")

    // Thursday, January 1, 2026, 12:00 UTC.
    private val noon = 1_767_268_800_000L

    @Test
    fun theDayIsTheFullDate() {
        assertThat(WalkSummaryWords.day(noon, Locale.US, utc)).isEqualTo("Thursday, January 1, 2026")
    }

    @Test
    fun aWalkWithinOneDayIsItsTwoTimes() {
        val hours = WalkSummaryWords.hours(noon, noon + 45 * MINUTE, Locale.US, utc)

        assertThat(hours.withPlainSpaces()).isEqualTo("12:00 PM – 12:45 PM")
    }

    @Test
    fun aWalkPastMidnightCarriesItsDays() {
        val hours = WalkSummaryWords.hours(noon + 11 * HOUR, noon + 13 * HOUR, Locale.US, utc)

        assertThat(hours).contains("Jan 1, 2026")
        assertThat(hours).contains("Jan 2, 2026")
    }

    @Test
    fun aWalkAClockPutBackIsItsStartAlone() {
        val hours = WalkSummaryWords.hours(noon, noon - HOUR, Locale.US, utc)

        assertThat(hours.withPlainSpaces()).isEqualTo("12:00 PM")
    }

    /** The JDK's US times put a narrow no-break space before "PM". */
    private fun String.withPlainSpaces(): String = replace('\u202F', ' ')

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
