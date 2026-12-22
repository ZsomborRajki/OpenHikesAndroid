package app.openhikes.core.common

import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import org.junit.Test

class HikeClockTest {
    private val device = TestClock(START)
    private val clock = HikeClock(device)

    @Test
    fun withNothingUnderWayItIsTheDevicesWallClock() {
        device.set(START.plusSeconds(3_600L))

        assertThat(clock.now()).isEqualTo(START.plusSeconds(3_600L))
        assertThat(clock.toWallClock(clock.nowEpochMillis())).isEqualTo(device.nowEpochMillis())
    }

    @Test
    fun aHeldClockRunsOnThroughAWallClockChangeInEitherDirection() {
        clock.hold(HikeClockUse.RECORDING)

        device.advanceBy(Duration.ofSeconds(10))
        device.set(START.minusSeconds(3_600L))
        assertThat(clock.now()).isEqualTo(START.plusSeconds(10L))

        device.advanceBy(Duration.ofSeconds(10))
        device.set(START.plusSeconds(86_400L))
        assertThat(clock.now()).isEqualTo(START.plusSeconds(20L))
    }

    @Test
    fun howLongAgoAMarkWasIsAskedWithoutHoldingTheClock() {
        clock.hold(HikeClockUse.RECORDING)
        val mark = clock.mark()
        val next = HikeClock(device)
        device.advanceBy(Duration.ofSeconds(90))
        device.set(START.plusSeconds(3_600L))

        assertThat(next.epochMillisCarriedOnFrom(mark)).isEqualTo(START.plusSeconds(90L).toEpochMilli())
        assertThat(next.now()).isEqualTo(START.plusSeconds(3_600L))
        assertThat(next.epochMillisCarriedOnFrom(null)).isEqualTo(START.plusSeconds(3_600L).toEpochMilli())
    }

    @Test
    fun aMomentIsPlacedByItsElapsedRealtimeAndBackAgain() {
        clock.hold(HikeClockUse.RECORDING)
        val elapsed = device.monotonicMillis()
        device.advanceBy(Duration.ofSeconds(10))
        device.set(START.plusSeconds(600L))

        assertThat(clock.epochMillisAt(elapsed)).isEqualTo(START.toEpochMilli())
        assertThat(clock.elapsedRealtimeAt(START.toEpochMilli())).isEqualTo(elapsed)
    }

    @Test
    fun aFixIsPutOnTheClockAsItRunsWhenTheFixIsUsed() {
        val delivered = LocationFix(
            latitude = 47.0,
            longitude = 12.0,
            timestampEpochMillis = clock.nowEpochMillis(),
            horizontalAccuracyMeters = 5.0,
            elapsedRealtimeMillis = device.monotonicMillis()
        )
        device.advanceBy(Duration.ofSeconds(2))
        device.set(device.now().minusSeconds(3_600L))

        assertThat(clock.nowEpochMillis() - clock.placed(delivered).timestampEpochMillis).isEqualTo(2_000L)
        val unstamped = delivered.copy(elapsedRealtimeMillis = null)
        assertThat(clock.placed(unstamped)).isEqualTo(unstamped)
    }

    @Test
    fun aHeldTimeIsConvertedToAndFromTheWallClockAsItReadsNow() {
        clock.hold(HikeClockUse.RECORDING)
        device.advanceBy(Duration.ofSeconds(30))
        device.set(device.now().plusSeconds(600L))

        assertThat(clock.toWallClock(START.toEpochMilli())).isEqualTo(START.plusSeconds(600L).toEpochMilli())
        assertThat(clock.fromWallClock(device.nowEpochMillis())).isEqualTo(clock.nowEpochMillis())
    }

    @Test
    fun itFollowsTheWallClockAgainOnlyOnceNothingHoldsIt() {
        clock.hold(HikeClockUse.FOLLOWING)
        clock.hold(HikeClockUse.RECORDING)
        device.set(START.plusSeconds(600L))

        clock.release(HikeClockUse.FOLLOWING)
        assertThat(clock.now()).isEqualTo(START)

        clock.release(HikeClockUse.RECORDING)
        assertThat(clock.now()).isEqualTo(START.plusSeconds(600L))
    }

    @Test
    fun whateverIsUnderWayTogetherIsOnOneClock() {
        clock.hold(HikeClockUse.FOLLOWING)
        device.set(START.plusSeconds(600L))
        val otherMark = TestClock(START.plusSeconds(9_000L)).mark()

        clock.hold(HikeClockUse.RECORDING)
        assertThat(clock.now()).isEqualTo(START)
        clock.hold(HikeClockUse.RECORDING, from = otherMark)
        assertThat(clock.now()).isEqualTo(START)
    }

    @Test
    fun aRecordingNeverTakesTheClockOfAWalkThatHasNotBegun() {
        clock.hold(HikeClockUse.SETTING_OFF)
        device.set(START.plusSeconds(600L))

        clock.hold(HikeClockUse.RECORDING)

        assertThat(clock.now()).isEqualTo(START.plusSeconds(600L))
    }

    @Test
    fun aMarkCarriesTheClockOnExactlyInTheSameBoot() {
        clock.hold(HikeClockUse.RECORDING)
        device.set(START.plusSeconds(600L))
        val mark = clock.mark()
        device.advanceBy(Duration.ofSeconds(40))
        device.set(START.minusSeconds(86_400L))

        val nextProcess = HikeClock(device)
        nextProcess.hold(HikeClockUse.RECORDING, from = mark)

        assertThat(nextProcess.now()).isEqualTo(START.plusSeconds(40L))
    }

    @Test
    fun acrossARebootTheWallClockSaysHowLongThePhoneWasOff() {
        clock.hold(HikeClockUse.RECORDING)
        // Wrong by ten minutes since the hike began: the hike's clock stays ten minutes behind it.
        device.set(START.plusSeconds(600L))
        val mark = clock.mark()
        device.reboot(offFor = Duration.ofMinutes(4), upFor = Duration.ofMinutes(1))

        val nextProcess = HikeClock(device)
        nextProcess.hold(HikeClockUse.RECORDING, from = mark)

        assertThat(nextProcess.now()).isEqualTo(START.plusSeconds(300L))
    }

    @Test
    fun aRebootIsToldFromElapsedRealtimeEvenWithoutABootCount() {
        val uncounted = object : OpenHikesClock by device {
            override fun bootCount(): Int = 0
        }
        val mark = uncounted.mark()
        device.reboot(offFor = Duration.ofMinutes(4), upFor = Duration.ofMinutes(1))

        val nextProcess = HikeClock(uncounted)
        nextProcess.hold(HikeClockUse.RECORDING, from = mark)

        assertThat(nextProcess.now()).isEqualTo(START.plusSeconds(300L))
    }

    @Test
    fun aWallClockFoundBehindAfterARebootNeverTakesTheHikeBack() {
        clock.hold(HikeClockUse.RECORDING)
        val mark = clock.mark()
        device.reboot(offFor = Duration.ofMinutes(1), upFor = Duration.ofSeconds(30))
        device.set(Instant.EPOCH)

        val nextProcess = HikeClock(device)
        nextProcess.hold(
            HikeClockUse.RECORDING,
            from = mark,
            notBeforeEpochMillis = START.plusSeconds(5L).toEpochMilli()
        )
        assertThat(nextProcess.now()).isEqualTo(START.plusSeconds(5L))

        device.advanceBy(Duration.ofSeconds(10))
        assertThat(nextProcess.now()).isEqualTo(START.plusSeconds(15L))
    }

    @Test
    fun aHikeWithoutAMarkGoesOnFromTheWallClockButNeverBehindItself() {
        clock.hold(HikeClockUse.RECORDING, from = null, notBeforeEpochMillis = START.minusSeconds(60L).toEpochMilli())
        assertThat(clock.now()).isEqualTo(START)
        clock.release(HikeClockUse.RECORDING)

        clock.hold(HikeClockUse.RECORDING, from = null, notBeforeEpochMillis = START.plusSeconds(60L).toEpochMilli())
        assertThat(clock.now()).isEqualTo(START.plusSeconds(60L))
    }

    private companion object {
        val START: Instant = Instant.parse("2026-08-14T09:00:00Z")
    }
}
