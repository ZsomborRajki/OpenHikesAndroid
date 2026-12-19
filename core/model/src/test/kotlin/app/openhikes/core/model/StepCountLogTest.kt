package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StepCountLogTest {
    private val t0 = 1_780_000_000_000L

    @Test
    fun stepsBetweenReadingsAreExactAndNoStepsAfterTheLastReading() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0, 1_000))
        log.add(run, StepCountSample(t0 + 10_000, 1_018))
        log.add(run, StepCountSample(t0 + 20_000, 1_036))
        log.confirmDelivered(run, t0 + 60_000)
        val trace = log.snapshot(nowEpochMillis = t0 + 60_000)

        assertThat(trace.stepsBetween(t0, t0 + 20_000)).isEqualTo(StepCountSpan(36, 36))
        // On-change counter: silence after the last reading, once the batch is delivered, means standing still.
        assertThat(trace.stepsBetween(t0 + 20_000, t0 + 60_000)).isEqualTo(StepCountSpan(0, 0))
        // Between readings the count is only bounded.
        assertThat(trace.stepsBetween(t0 + 5_000, t0 + 20_000)).isEqualTo(StepCountSpan(18, 36))
    }

    @Test
    fun walkingTimeLeavesOutARestBetweenReadings() {
        // 9 steps every 5 s for a minute, two minutes without a step, then a minute more.
        val log = StepCountLog()
        val run = log.begin(t0)
        var count = 1_000L
        for (second in (0..60 step 5) + (185..240 step 5)) {
            log.add(run, StepCountSample(t0 + second * 1_000L, count))
            count += 9
        }
        val trace = log.snapshot(nowEpochMillis = t0 + 240_000)

        assertThat(trace.walkingMillisBetween(t0, t0 + 60_000)).isEqualTo(60_000L)
        assertThat(trace.walkingMillisBetween(t0, t0 + 240_000)).isEqualTo(60_000L + 55_000L)
        assertThat(trace.walkingMillisBetween(t0 - 1, t0 + 60_000)).isNull()
    }

    @Test
    fun silenceTheHardwareNeverConfirmedCoversNothing() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0, 1_000))
        log.add(run, StepCountSample(t0 + 20_000, 1_036))
        log.confirmDelivered(run, t0 + 30_000)
        // Stopped at 60 s, but the flush at Stop never completed: readings may still sit in the batch.
        log.end(t0 + 60_000)
        val trace = log.snapshot(nowEpochMillis = t0 + 90_000)

        assertThat(trace.stepsBetween(t0, t0 + 30_000)).isEqualTo(StepCountSpan(36, 36))
        assertThat(trace.stepsBetween(t0, t0 + 50_000)).isNull()

        // A late confirmation never reaches past the stop.
        log.confirmDelivered(run, t0 + 90_000)
        assertThat(log.snapshot(t0 + 90_000).stepsBetween(t0, t0 + 60_000)).isEqualTo(StepCountSpan(36, 36))
        assertThat(log.snapshot(t0 + 90_000).stepsBetween(t0, t0 + 70_000)).isNull()
    }

    @Test
    fun aSensorThatReportsLateLeavesTheStartUncovered() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0 + 30_000, 500))
        log.add(run, StepCountSample(t0 + 40_000, 518))
        val trace = log.snapshot(nowEpochMillis = t0 + 60_000)

        assertThat(trace.stepsBetween(t0, t0 + 40_000)).isNull()
        assertThat(trace.stepsBetween(t0 + 30_000, t0 + 40_000)).isEqualTo(StepCountSpan(18, 18))
    }

    @Test
    fun aReadingStampedBeforeListeningIsTheCountAtTheStart() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0 - 3_600_000, 500))
        log.add(run, StepCountSample(t0 + 10_000, 518))

        assertThat(log.snapshot(t0 + 10_000).stepsBetween(t0, t0 + 10_000)).isEqualTo(StepCountSpan(18, 18))
    }

    @Test
    fun aCounterResetEndsTheRunSoNoIntervalSpansIt() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0, 9_000))
        log.add(run, StepCountSample(t0 + 10_000, 9_018))
        log.add(run, StepCountSample(t0 + 20_000, 4))
        log.add(run, StepCountSample(t0 + 30_000, 22))
        val trace = log.snapshot(t0 + 30_000)

        assertThat(trace.stepsBetween(t0, t0 + 30_000)).isNull()
        assertThat(trace.stepsBetween(t0 + 20_000, t0 + 30_000)).isEqualTo(StepCountSpan(18, 18))
    }

    @Test
    fun aPauseSplitsRunsAndStepsWhileStoppedAreNeverCounted() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0, 100))
        log.add(run, StepCountSample(t0 + 10_000, 118))
        log.end(t0 + 10_000)
        // Arrives after the end: discarded.
        log.add(run, StepCountSample(t0 + 40_000, 300))
        val resumed = log.begin(t0 + 60_000)
        log.add(resumed, StepCountSample(t0 + 60_000, 400))
        log.add(resumed, StepCountSample(t0 + 70_000, 418))
        val trace = log.snapshot(t0 + 70_000)

        assertThat(trace.stepsBetween(t0, t0 + 70_000)).isNull()
        assertThat(trace.stepsBetween(t0 + 60_000, t0 + 70_000)).isEqualTo(StepCountSpan(18, 18))
    }

    @Test
    fun aLateReadingFromTheListenerBeforeAPauseNeverLandsInTheNextRun() {
        val log = StepCountLog()
        val beforePause = log.begin(t0)
        log.add(beforePause, StepCountSample(t0, 100))
        log.end(t0 + 10_000)
        val resumed = log.begin(t0 + 60_000)
        log.add(resumed, StepCountSample(t0 + 60_000, 400))
        // The paused listener's batch arrives only now.
        log.add(beforePause, StepCountSample(t0 + 8_000, 112))
        log.confirmDelivered(beforePause, t0 + 10_000)
        log.add(resumed, StepCountSample(t0 + 70_000, 418))
        val trace = log.snapshot(t0 + 70_000)

        assertThat(trace.stepsBetween(t0, t0 + 10_000)).isEqualTo(StepCountSpan(12, 12))
        assertThat(trace.stepsBetween(t0 + 60_000, t0 + 70_000)).isEqualTo(StepCountSpan(18, 18))
    }

    @Test
    fun aReadingAfterClearFromTheOldRecordingIsDropped() {
        val log = StepCountLog()
        val old = log.begin(t0)
        log.clear()
        val fresh = log.begin(t0 + 60_000)
        log.add(old, StepCountSample(t0 + 61_000, 100))
        log.add(fresh, StepCountSample(t0 + 62_000, 500))
        log.confirmDelivered(old, t0 + 90_000)
        log.confirmDelivered(fresh, t0 + 70_000)

        assertThat(log.snapshot(t0 + 70_000).stepsBetween(t0 + 62_000, t0 + 70_000)).isEqualTo(StepCountSpan(0, 0))
        assertThat(log.snapshot(t0 + 70_000).stepsBetween(t0 + 61_000, t0 + 70_000)).isNull()
    }

    @Test
    fun batchedReadingsDeliveredAfterStopJoinTheClosedRun() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0, 100))
        log.end(t0 + 30_000)
        log.add(run, StepCountSample(t0 + 20_000, 136))
        log.confirmDelivered(run, t0 + 30_000)

        assertThat(log.snapshot(t0 + 90_000).stepsBetween(t0, t0 + 30_000)).isEqualTo(StepCountSpan(36, 36))
    }

    @Test
    fun readingsGoingBackInTimeAreIgnored() {
        val log = StepCountLog()
        val run = log.begin(t0)
        log.add(run, StepCountSample(t0 + 10_000, 100))
        log.add(run, StepCountSample(t0 + 5_000, 50))

        assertThat(log.snapshot(t0 + 10_000).stepsBetween(t0 + 10_000, t0 + 10_000)).isEqualTo(StepCountSpan(0, 0))
    }

    @Test
    fun closeReadingsAreThinnedWithoutLosingTheBounds() {
        val log = StepCountLog(maximumSamples = 10_000)
        val run = log.begin(t0)
        for (second in 0..600) {
            log.add(run, StepCountSample(t0 + second * 1_000L, 1_000L + second * 2))
        }
        val trace = log.snapshot(t0 + 600_000)
        val span = trace.stepsBetween(t0 + 100_000, t0 + 500_000)!!

        assertThat(span.minimum).isAtMost(800)
        assertThat(span.maximum).isAtLeast(800)
        assertThat(span.width).isAtMost(20)
    }

    @Test
    fun theSampleCapStopsGrowthAndClearForgetsEverything() {
        val log = StepCountLog(maximumSamples = 3)
        val run = log.begin(t0)
        for (index in 0..9) log.add(run, StepCountSample(t0 + index * 10_000L, index * 18L))

        assertThat(log.snapshot(t0 + 100_000).stepsBetween(t0, t0 + 20_000)).isEqualTo(StepCountSpan(36, 36))
        // Steps went on past the cap, so nothing after the last kept reading is known.
        assertThat(log.snapshot(t0 + 100_000).stepsBetween(t0, t0 + 90_000)).isNull()

        log.clear()
        assertThat(log.snapshot(t0 + 100_000).isEmpty).isTrue()
        log.add(run, StepCountSample(t0 + 1_000, 1))
        assertThat(log.snapshot(t0 + 100_000).isEmpty).isTrue()
    }
}
