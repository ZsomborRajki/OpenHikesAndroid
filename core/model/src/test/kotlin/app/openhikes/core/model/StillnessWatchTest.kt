package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StillnessWatchTest {
    private val t0 = 1_700_000_000_000L

    @Test
    fun remindsOnceAfterFifteenMinutesStationaryAndRearmsAfterMoving() {
        val watch = StillnessWatch()

        val (w1, f1) = watch.observe(isStationary = true, atEpochMillis = t0)
        assertThat(f1).isFalse()

        val (w2, f2) = w1.observe(
            isStationary = true,
            atEpochMillis = t0 + HikeReminderPolicy.STILL_FOR_MILLIS - 1_000L
        )
        assertThat(f2).isFalse()

        val (w3, f3) = w2.observe(
            isStationary = true,
            atEpochMillis = t0 + HikeReminderPolicy.STILL_FOR_MILLIS
        )
        assertThat(f3).isTrue()

        // Staying stationary does not repeat.
        val (w4, f4) = w3.observe(
            isStationary = true,
            atEpochMillis = t0 + HikeReminderPolicy.STILL_FOR_MILLIS * 2
        )
        assertThat(f4).isFalse()

        // Moving resets the watch so a later stop can remind again.
        val resumeAt = t0 + HikeReminderPolicy.STILL_FOR_MILLIS * 2 + 10_000L
        val (w5, f5) = w4.observe(isStationary = false, atEpochMillis = resumeAt)
        assertThat(f5).isFalse()

        val stop2Start = t0 + HikeReminderPolicy.STILL_FOR_MILLIS * 3
        val (w6, f6) = w5.observe(isStationary = true, atEpochMillis = stop2Start)
        assertThat(f6).isFalse()
        val (_, f7) = w6.observe(isStationary = true, atEpochMillis = stop2Start + HikeReminderPolicy.STILL_FOR_MILLIS)
        assertThat(f7).isTrue()
    }

    @Test
    fun retractReportAllowsRetryWithoutLosingStillnessDuration() {
        val (w1, _) = StillnessWatch().observe(isStationary = true, atEpochMillis = t0)
        val (w2, fired) = w1.observe(isStationary = true, atEpochMillis = t0 + HikeReminderPolicy.STILL_FOR_MILLIS)
        assertThat(fired).isTrue()

        val retracted = w2.retractReport()
        val (_, retryFired) = retracted.observe(
            isStationary = true,
            atEpochMillis = t0 + HikeReminderPolicy.STILL_FOR_MILLIS + 10_000L
        )
        assertThat(retryFired).isTrue()
    }
}
