package app.openhikes.wear.follow

import android.location.Location
import android.location.LocationManager
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.RecordingFixPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** [toFix]: whether a fix is fresh is a matter of elapsed realtime on the watch too. */
@RunWith(RobolectricTestRunner::class)
class WatchLocationFixTest {
    private val device = TestClock()
    private val clock = HikeClock(device)

    @Test
    fun aFreshFixIsKeptHoweverFarTheSatellitesTimeIsFromTheWatchs() {
        for (secondsApart in listOf(-600L, -6L, 31L, 600L)) {
            assertWithMessage("watch $secondsApart s ahead")
                .that(isAccepted(satelliteTimeMillis = device.nowEpochMillis() - secondsApart * 1_000L))
                .isTrue()
        }
    }

    @Test
    fun aFixThatIsOldByElapsedRealtimeIsRefusedThoughItsSatelliteTimeIsTheWatchs() {
        val age = Duration.ofSeconds(31)

        assertThat(isAccepted(satelliteTimeMillis = device.nowEpochMillis(), age = age)).isFalse()
    }

    private fun isAccepted(satelliteTimeMillis: Long, age: Duration = Duration.ZERO): Boolean {
        val location = Location(LocationManager.FUSED_PROVIDER).apply {
            latitude = 47.0
            longitude = 19.0
            accuracy = 5f
            time = satelliteTimeMillis
            elapsedRealtimeNanos = (device.monotonicMillis() - age.toMillis()) * 1_000_000L
        }
        return RecordingFixPolicy.accepts(
            location.toFix(clock),
            afterPrevious = null,
            nowEpochMillis = clock.nowEpochMillis()
        )
    }
}
