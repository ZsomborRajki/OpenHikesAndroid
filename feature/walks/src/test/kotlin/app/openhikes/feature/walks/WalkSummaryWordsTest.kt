package app.openhikes.feature.walks

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Test

class WalkSummaryWordsTest {
    private val berlin = ZoneId.of("Europe/Berlin")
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
    fun aWalkAcrossTheAutumnChangeShowsBothOffsets() {
        val start = 1_792_889_400_000L
        val end = 1_792_890_600_000L
        val hours = WalkSummaryWords.hours(start, end, Locale.GERMANY, berlin, is24Hour = true)
        val (started, ended) = WalkSummaryWords.timestamps(start, end, Locale.GERMANY, berlin, is24Hour = true)

        assertThat(hours).isEqualTo("02:50 GMT+02:00 – 02:10 GMT+01:00")
        assertThat(started).endsWith("02:50 GMT+02:00")
        assertThat(ended).endsWith("02:10 GMT+01:00")
    }

    @Test
    fun aPhoneLanguageWithoutATranslationLeavesNoWordOfItsOwnInTheOffsets() {
        val hours = WalkSummaryWords.hours(
            1_792_889_400_000L,
            1_792_890_600_000L,
            Locale.forLanguageTag("bg-BG"),
            berlin,
            is24Hour = true
        )

        assertThat(hours).contains("GMT+02:00")
        assertThat(hours).doesNotContainMatch("\\p{IsCyrillic}")
    }

    @Test
    fun aRepeatedLocalTimeStillShowsBothEnds() {
        val start = Instant.parse("2026-10-25T00:30:00Z").toEpochMilli()
        val hours = WalkSummaryWords.hours(start, start + HOUR, Locale.US, berlin, is24Hour = false)

        assertThat(hours.withPlainSpaces()).isEqualTo("2:30 AM GMT+02:00 – 2:30 AM GMT+01:00")
    }

    @Test
    fun aWalkAcrossTheSpringChangeShowsTheSkippedHour() {
        val start = Instant.parse("2026-03-29T00:50:00Z").toEpochMilli()
        val hours = WalkSummaryWords.hours(start, start + 20 * MINUTE, Locale.GERMANY, berlin, is24Hour = true)

        assertThat(hours).isEqualTo("01:50 GMT+01:00 – 03:10 GMT+02:00")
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
