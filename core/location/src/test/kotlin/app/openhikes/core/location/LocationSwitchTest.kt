package app.openhikes.core.location

import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import org.junit.Test

/** What each fix says of Location having been off before it. */
class LocationSwitchTest {
    private val clock = TestClock()
    private val switch = LocationSwitch(clock)

    @Test
    fun aFlickerIsOnEveryFixAfterItAndOnNoneBefore() {
        val before = fixAfter(Duration.ofSeconds(1))
        assertThat(before.locationOffAtElapsedMillis).isNull()

        clock.advanceBy(Duration.ofSeconds(1))
        val wentOffAt = clock.monotonicMillis()
        switch.stands(isOff = false, wentOff = true)
        assertThat(switch.isOff.value).isFalse()

        // Delivered late, it is from before Location went off.
        assertThat(switch.marked(before).locationOffAtElapsedMillis).isNull()
        assertThat(fixAfter(Duration.ofSeconds(1)).locationOffAtElapsedMillis).isEqualTo(wentOffAt)
        assertThat(fixAfter(Duration.ofSeconds(1)).locationOffAtElapsedMillis).isEqualTo(wentOffAt)
    }

    @Test
    fun offAgainBeforeAFixCameIsOneStretchFromWhenItBegan() {
        fixAfter(Duration.ofSeconds(1))
        val firstWentOffAt = clock.monotonicMillis()
        repeat(3) {
            switch.stands(isOff = true)
            clock.advanceBy(Duration.ofSeconds(5))
            switch.stands(isOff = false)
            clock.advanceBy(Duration.ofSeconds(1))
        }
        assertThat(fixAfter(Duration.ofSeconds(1)).locationOffAtElapsedMillis).isEqualTo(firstWentOffAt)

        val wentOffAgainAt = clock.monotonicMillis()
        switch.stands(isOff = true)
        assertThat(fixAfter(Duration.ofSeconds(1)).locationOffAtElapsedMillis).isEqualTo(wentOffAgainAt)
        assertThat(switch.isOff.value).isFalse()
    }

    @Test
    fun theSameWordTwiceIsOneOutage() {
        fixAfter(Duration.ofSeconds(1))
        val wentOffAt = clock.monotonicMillis()
        switch.stands(isOff = true)
        clock.advanceBy(Duration.ofSeconds(2))
        switch.stands(isOff = true)
        assertThat(switch.offAtElapsedMillis.value).isEqualTo(wentOffAt)
    }

    private fun fixAfter(duration: Duration): LocationFix {
        clock.advanceBy(duration)
        return switch.marked(
            LocationFix(
                latitude = 47.71842,
                longitude = 12.83177,
                timestampEpochMillis = clock.nowEpochMillis(),
                horizontalAccuracyMeters = 4.0,
                elapsedRealtimeMillis = clock.monotonicMillis()
            )
        )
    }
}
