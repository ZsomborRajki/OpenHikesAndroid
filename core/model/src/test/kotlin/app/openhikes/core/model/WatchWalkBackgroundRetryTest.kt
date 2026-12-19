package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchWalkBackgroundRetryTest {
    @Test
    fun attemptsComeAtLeastFiveFifteenThirtyFiveAndSeventyFiveMinutesAfterTheRoundThatArmedThem() {
        val minutesIn = (1..WatchWalkBackgroundRetry.MAX_ATTEMPTS)
            .runningFold(0L) { elapsed, attempt -> elapsed + WatchWalkBackgroundRetry.delayBeforeMillis(attempt) }
            .drop(1)
            .map { it / 60_000L }

        assertThat(minutesIn).containsExactly(5L, 15L, 35L, 75L).inOrder()
    }

    @Test
    fun laterAttemptsOfALongerScheduleWaitLongerUpToWorkManagersCeiling() {
        val waits = (5..9).map { WatchWalkBackgroundRetry.delayBeforeMillis(it) / 60_000L }

        assertThat(waits).containsExactly(80L, 160L, 300L, 300L, 300L).inOrder()
    }

    @Test
    fun theFirstAttemptComesAfterTheProcesssOwnRetriesHaveHadTheirChance() {
        val ownRetriesWithinIt = WatchWalkRetryPolicy.delayMillis(1) + WatchWalkRetryPolicy.delayMillis(2)

        assertThat(WatchWalkBackgroundRetry.delayBeforeMillis(1)).isGreaterThan(ownRetriesWithinIt)
    }

    @Test
    fun eachVersionOfAWalkGetsFourAttemptsAndNoMore() {
        var count: WatchWalkRetryCount? = null
        val left = (1..WatchWalkBackgroundRetry.MAX_ATTEMPTS + 2).map {
            val before = WatchWalkBackgroundRetry.hasAttemptsLeft(count, DIGEST)
            count = WatchWalkBackgroundRetry.counted(count, DIGEST)
            before
        }

        assertThat(left).containsExactly(true, true, true, true, false, false).inOrder()
        assertThat(count).isEqualTo(WatchWalkRetryCount(DIGEST, WatchWalkBackgroundRetry.MAX_ATTEMPTS))
    }

    @Test
    fun attemptsSpentOnOneVersionAreNotSpentOnAnother() {
        val spent = WatchWalkRetryCount(DIGEST, WatchWalkBackgroundRetry.MAX_ATTEMPTS)

        assertThat(WatchWalkBackgroundRetry.hasAttemptsLeft(spent, DIGEST)).isFalse()
        assertThat(WatchWalkBackgroundRetry.hasAttemptsLeft(spent, OTHER_DIGEST)).isTrue()
        assertThat(
            WatchWalkBackgroundRetry.counted(spent, OTHER_DIGEST)
        ).isEqualTo(WatchWalkRetryCount(OTHER_DIGEST, 1))
    }

    @Test
    fun aWalkLeftUnsentOrARecordingUnderWayTriesAgainOnlyWhileAWalkHasAttemptsLeft() {
        listOf(WatchWalkRetrySituation.LEFT_UNSENT, WatchWalkRetrySituation.RECORDING).forEach { situation ->
            assertThat(WatchWalkRetryOutcome(situation, attemptsLeft = true).triesAgain).isTrue()
            assertThat(WatchWalkRetryOutcome(situation, attemptsLeft = false).triesAgain).isFalse()
        }
    }

    @Test
    fun nothingToOfferAnUncountedAttemptNoPhoneOrEverythingDeliveredEndsTheRetryAtOnce() {
        listOf(
            WatchWalkRetrySituation.NOTHING_TO_OFFER,
            WatchWalkRetrySituation.UNCOUNTED,
            WatchWalkRetrySituation.PHONE_OUT_OF_REACH,
            WatchWalkRetrySituation.DELIVERED
        ).forEach { situation ->
            assertThat(WatchWalkBackgroundRetry.triesAgain(situation, attemptsLeft = true)).isFalse()
        }
    }

    private companion object {
        val DIGEST = "a".repeat(64)
        val OTHER_DIGEST = "b".repeat(64)
    }
}
