package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import org.junit.Test

/** The cases of the iOS app's `PlausibleTimestampTests`. */
class PlausibleTimestampTest {
    @Test
    fun aPlaceholderTimeIsReadAsMissing() {
        val placeholders = mapOf(
            "0001-01-01T00:00:00Z" to "DateTime.MinValue",
            "1970-01-01T00:00:00Z" to "the Unix epoch",
            "1989-12-31T00:00:00Z" to "the FIT epoch"
        )
        for ((time, why) in placeholders) {
            assertWithMessage(why).that(validated(Instant.parse(time).toEpochMilli())).isNull()
        }
    }

    @Test
    fun aRecentTimePassesThroughUnchanged() {
        assertThat(validated(NOW - HOUR_MILLIS)).isEqualTo(NOW - HOUR_MILLIS)
    }

    @Test
    fun theFarthestTimesAreMissing() {
        assertThat(validated(Long.MIN_VALUE)).isNull()
        assertThat(validated(Long.MAX_VALUE)).isNull()
    }

    @Test
    fun theEarliestTimeIsIncludedAndAnythingBeforeItIsMissing() {
        val earliest = Instant.parse("1990-01-01T00:00:00Z").toEpochMilli()
        assertThat(validated(earliest)).isEqualTo(earliest)
        assertThat(validated(earliest - 1)).isNull()
    }

    @Test
    fun theWindowIsADayWidePastNowAndATimeBeyondItIsMissing() {
        assertThat(validated(NOW + HOUR_MILLIS)).isEqualTo(NOW + HOUR_MILLIS)
        assertThat(validated(NOW + 2 * DAY_MILLIS)).isNull()
        assertThat(validated(NOW + DAY_MILLIS)).isEqualTo(NOW + DAY_MILLIS)
        assertThat(validated(NOW + DAY_MILLIS + 1)).isNull()
    }

    @Test
    fun noTimeStaysNoTime() {
        assertThat(validated(null)).isNull()
    }

    private fun validated(epochMillis: Long?): Long? = PlausibleTimestamp.validated(epochMillis, NOW)

    private companion object {
        const val NOW = 1_792_000_000_000L
        const val HOUR_MILLIS = 3_600_000L
        const val DAY_MILLIS = 86_400_000L
    }
}
