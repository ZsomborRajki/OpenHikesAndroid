package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchWalkBackgroundRetryTest {
    @Test
    fun attemptsComeAboutFiveFifteenThirtyFiveAndSeventyFiveMinutesAfterTheAsk() {
        val minutesIn = (1..WatchWalkBackgroundRetry.MAX_ATTEMPTS)
            .runningFold(0L) { elapsed, attempt -> elapsed + WatchWalkBackgroundRetry.delayBeforeMillis(attempt) }
            .drop(1)
            .map { it / 60_000L }

        assertThat(minutesIn).containsExactly(5L, 15L, 35L, 75L).inOrder()
    }

    @Test
    fun theFirstAttemptComesAfterTheProcesssOwnRetriesHaveHadTheirChance() {
        val ownRetriesWithinIt = WatchWalkRetryPolicy.delayMillis(1) + WatchWalkRetryPolicy.delayMillis(2)

        assertThat(WatchWalkBackgroundRetry.delayBeforeMillis(1)).isGreaterThan(ownRetriesWithinIt)
    }

    @Test
    fun aWalkLeftUnsentOrARecordingUnderWayTriesAgainUntilTheLastAttempt() {
        listOf(WatchWalkRetrySituation.LEFT_UNSENT, WatchWalkRetrySituation.RECORDING).forEach { situation ->
            val again = (1..WatchWalkBackgroundRetry.MAX_ATTEMPTS).map {
                WatchWalkBackgroundRetry.triesAgain(it, situation)
            }

            assertThat(again).containsExactly(true, true, true, false).inOrder()
        }
    }

    @Test
    fun nothingToOfferNoPhoneInReachOrEverythingDeliveredEndsTheRetryAtOnce() {
        listOf(
            WatchWalkRetrySituation.NOTHING_TO_OFFER,
            WatchWalkRetrySituation.PHONE_OUT_OF_REACH,
            WatchWalkRetrySituation.DELIVERED
        ).forEach { situation ->
            assertThat(WatchWalkBackgroundRetry.triesAgain(1, situation)).isFalse()
        }
    }

    @Test
    fun anAttemptPastTheLastNeverRuns() {
        val last = WatchWalkBackgroundRetry.MAX_ATTEMPTS

        assertThat(WatchWalkBackgroundRetry.mayAttempt(1)).isTrue()
        assertThat(WatchWalkBackgroundRetry.mayAttempt(last)).isTrue()
        assertThat(WatchWalkBackgroundRetry.mayAttempt(last + 1)).isFalse()
        assertThat(WatchWalkBackgroundRetry.mayAttempt(0)).isFalse()
        assertThat(WatchWalkBackgroundRetry.triesAgain(last + 1, WatchWalkRetrySituation.LEFT_UNSENT)).isFalse()
    }
}
