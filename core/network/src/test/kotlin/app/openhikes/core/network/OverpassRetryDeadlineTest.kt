package app.openhikes.core.network

import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import org.junit.Test

class OverpassRetryDeadlineTest {
    @Test
    fun rateLimitUsesSixtySecondDefaultAndExpiresAtExactBoundary() {
        val clock = TestClock(0L)
        val deadline = OverpassRetryDeadline(clock)
        assertThat(deadline.isCoolingDown()).isFalse()

        deadline.recordRateLimit()
        assertThat(deadline.isCoolingDown()).isTrue()

        clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS - 1L))
        assertThat(deadline.isCoolingDown()).isTrue()

        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()
    }

    @Test
    fun busyWaitIsShorterThanQuotaWaitAndHonorsBoundedRetryAfter() {
        val clock = TestClock(Instant.parse("2026-11-23T08:00:00Z"))
        val deadline = OverpassRetryDeadline(clock)

        deadline.recordBusy()
        assertThat(OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS)
            .isLessThan(OverpassRetryDeadline.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS)
        clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS - 1L))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()

        deadline.recordBusy("300")
        clock.advanceBy(Duration.ofSeconds(61))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofSeconds(239))
        assertThat(deadline.isCoolingDown()).isFalse()
    }

    @Test
    fun clampsHugeRetryAfterAndFallsBackOnMalformedHeaders() {
        val clock = TestClock(Instant.parse("2026-11-23T08:00:00Z"))
        val deadline = OverpassRetryDeadline(clock)

        deadline.recordBusy("86400")
        clock.advanceBy(Duration.ofMillis(RetryAfterParser.MAX_DELAY_MILLIS - 1L))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()

        deadline.recordRateLimit("not-a-header")
        clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS - 1L))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()

        deadline.recordBusy("Mon, 23 Nov 2026 07:00:00 GMT")
        clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_BUSY_COOLDOWN_MILLIS - 1L))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()
    }

    @Test
    fun shorterWaitNeverShrinksAnExistingLongerDeadline() {
        val clock = TestClock(Instant.parse("2026-11-23T08:00:00Z"))
        val deadline = OverpassRetryDeadline(clock)

        deadline.recordRateLimit("300")
        clock.advanceBy(Duration.ofSeconds(1))
        deadline.recordBusy()
        deadline.recordRateLimit("10")

        clock.advanceBy(Duration.ofSeconds(298))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofSeconds(1))
        assertThat(deadline.isCoolingDown()).isFalse()
    }

    @Test
    fun honorsImfFixDateAcrossRateLimitAndBusyCalls() {
        val clock = TestClock(Instant.parse("2026-11-23T08:00:00Z"))
        val deadline = OverpassRetryDeadline(clock)

        deadline.recordBusy("Mon, 23 Nov 2026 08:02:30 GMT")
        clock.advanceBy(Duration.ofMillis(149_999L))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()
    }

    @Test
    fun aClockSetBackDoesNotProlongTheWait() {
        val clock = TestClock(Instant.parse("2026-11-23T08:00:00Z"))
        val deadline = OverpassRetryDeadline(clock)
        deadline.recordRateLimit()

        clock.set(Instant.parse("2026-11-23T06:00:00Z"))
        clock.advanceBy(Duration.ofMillis(OverpassRetryDeadline.DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS - 1L))
        assertThat(deadline.isCoolingDown()).isTrue()
        clock.advanceBy(Duration.ofMillis(1L))
        assertThat(deadline.isCoolingDown()).isFalse()
    }
}
