package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ClockPatternTest {
    @Test
    fun aSpaceBeforeOrAfterTheDayPeriodNoLongerBreaks() {
        assertThat(ClockPattern.keepDayPeriodTogether("h:mm a")).isEqualTo("h:mm\u202Fa")
        assertThat(ClockPattern.keepDayPeriodTogether("a h:mm")).isEqualTo("a\u202Fh:mm")
        assertThat(ClockPattern.keepDayPeriodTogether("h:mm B")).isEqualTo("h:mm\u202FB")
    }

    @Test
    fun otherSpacesQuotedLiteralsAndTwentyFourHourPatternsAreLeftAlone() {
        assertThat(ClockPattern.keepDayPeriodTogether("MMM d, y, h:mm a")).isEqualTo("MMM d, y, h:mm\u202Fa")
        assertThat(ClockPattern.keepDayPeriodTogether("HH:mm")).isEqualTo("HH:mm")
        assertThat(ClockPattern.keepDayPeriodTogether("d MMM y 'à' HH:mm")).isEqualTo("d MMM y 'à' HH:mm")
        assertThat(ClockPattern.keepDayPeriodTogether("h 'a m' x")).isEqualTo("h 'a m' x")
    }
}
