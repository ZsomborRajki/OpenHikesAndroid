package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import org.junit.Test

class RetryAfterParserTest {
    @Test
    fun parsesDeltaSecondsAndClampsAtFifteenMinutesFor429And503Only() {
        assertThat(RetryAfterParser.parseDelayMillis(429, "120", 1_000L)).isEqualTo(120_000L)
        assertThat(RetryAfterParser.parseDelayMillis(503, "3600", 1_000L))
            .isEqualTo(RetryAfterParser.MAX_DELAY_MILLIS)
        assertThat(RetryAfterParser.parseDelayMillis(429, "0", 1_000L)).isNull()
        assertThat(RetryAfterParser.parseDelayMillis(500, "120", 1_000L)).isNull()
        assertThat(RetryAfterParser.parseDelayMillis(504, "120", 1_000L)).isNull()
    }

    @Test
    fun parsesImfFixDateAndRejectsPastOrInvalidDates() {
        val now = Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()
        val future = RetryAfterParser.parseDelayMillis(503, "Mon, 23 Nov 2026 08:02:30 GMT", now)
        assertThat(future).isEqualTo(150_000L)

        val farFuture = RetryAfterParser.parseDelayMillis(429, "Mon, 23 Nov 2026 12:00:00 GMT", now)
        assertThat(farFuture).isEqualTo(RetryAfterParser.MAX_DELAY_MILLIS)

        val past = RetryAfterParser.parseDelayMillis(503, "Mon, 23 Nov 2026 07:59:00 GMT", now)
        assertThat(past).isNull()

        assertThat(RetryAfterParser.parseDelayMillis(429, "not-a-date", now)).isNull()
    }

    @Test
    fun parseHeaderDelayMillisRejectsMalformedValuesAndClampsOverflowDigits() {
        val now = Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()

        assertThat(RetryAfterParser.parseHeaderDelayMillis(" 300 ", now)).isEqualTo(300_000L)
        assertThat(RetryAfterParser.parseHeaderDelayMillis("99999999999999999999999999", now))
            .isEqualTo(RetryAfterParser.MAX_DELAY_MILLIS)
        assertThat(RetryAfterParser.parseHeaderDelayMillis("Mon, 23 Nov 2026 08:05:00 GMT", now))
            .isEqualTo(300_000L)

        val malformed = listOf(
            null,
            "",
            "   ",
            "0",
            "00000000000000000000000000",
            "-10",
            "+60",
            "60.5",
            "1e400",
            "Infinity",
            "Mon, 23 Nov 2026 08:00:00 GMT",
            "Mon, 31 Nov 2026 08:02:30 GMT",
            "Tue, 23 Nov 2026 08:02:30 GMT",
            "Mon, 23 Nov 2026 08:02:30 UTC"
        )
        for (value in malformed) {
            assertThat(RetryAfterParser.parseHeaderDelayMillis(value, now)).isNull()
        }
    }

    @Test
    fun aCallersOwnBoundReplacesFifteenMinutes() {
        val now = Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()

        assertThat(RetryAfterParser.parseHeaderDelayMillis("7200", now, Long.MAX_VALUE)).isEqualTo(7_200_000L)
        assertThat(RetryAfterParser.parseHeaderDelayMillis("Mon, 23 Nov 2026 12:00:00 GMT", now, Long.MAX_VALUE))
            .isEqualTo(14_400_000L)
        assertThat(RetryAfterParser.parseHeaderDelayMillis("99999999999999999999999999", now, Long.MAX_VALUE))
            .isEqualTo(Long.MAX_VALUE)
    }
}
