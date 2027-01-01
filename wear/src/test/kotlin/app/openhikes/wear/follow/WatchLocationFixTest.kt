package app.openhikes.wear.follow

import android.location.Location
import android.location.LocationManager
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.RecordingFixPolicy
import app.openhikes.core.testing.FakeGeoidModel
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.seaLevelHeights
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [toFix]: whether a fix is fresh is a matter of elapsed realtime on the watch too, and its height is
 * above the sea.
 */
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

    @Test
    fun theHeightIsTheOneAboveTheSeaAsAndroidGivesItOrConverted() {
        val location = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 47.0
            longitude = 19.0
            altitude = 545.0
            verticalAccuracyMeters = 3f
        }
        val heights = seaLevelHeights(FakeGeoidModel(seaLevelMeters = 45.0))

        assertThat(location.toFix(clock, heights).elevationMeters).isEqualTo(500.0)
        location.mslAltitudeMeters = 499.0
        location.mslAltitudeAccuracyMeters = 5f
        assertThat(location.toFix(clock, heights).elevationMeters).isEqualTo(499.0)
        assertThat(location.toFix(clock, heights).verticalAccuracyMeters).isEqualTo(5.0)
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
            location.toFix(clock, seaLevelHeights()),
            afterPrevious = null,
            nowEpochMillis = clock.nowEpochMillis()
        )
    }
}
