package app.openhikes.core.location

import android.location.Location
import android.location.LocationManager
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.RecordingElevationFilter
import app.openhikes.core.testing.FakeGeoidModel
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.seaLevelHeights
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** [toLocationFix]: a fix's height is above the sea, or it has none. */
@RunWith(RobolectricTestRunner::class)
class LocationFixHeightTest {
    private val geoid = FakeGeoidModel(seaLevelMeters = 45.0)
    private val location = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = 47.71842
        longitude = 12.83177
        accuracy = 4f
        altitude = 545.0
        verticalAccuracyMeters = 3f
    }

    private fun fix() = location.toLocationFix(HikeClock(TestClock()), seaLevelHeights(geoid))

    @Test
    fun theHeightAndAccuracyAndroidGivesAboveTheSeaAreTaken() {
        location.mslAltitudeMeters = 499.0
        location.mslAltitudeAccuracyMeters = 5f

        assertThat(fix().elevationMeters).isEqualTo(499.0)
        assertThat(fix().verticalAccuracyMeters).isEqualTo(5.0)
    }

    @Test
    fun aHeightAboveTheEllipsoidAloneIsConverted() {
        assertThat(fix().elevationMeters).isEqualTo(500.0)
        assertThat(fix().verticalAccuracyMeters).isEqualTo(3.0)
    }

    /** As *Record Instead* does: it hands the recording the trail's heights, which are above the sea. */
    @Test
    fun levelGroundAfterATrailsOwnHeightsIsNoClimb() {
        val filter = RecordingElevationFilter().apply {
            restart(elevationMeters = 500.0)
            update(relativeAltitudeMeters = 0.0)
        }

        repeat(600) { assertThat(filter.elevation(fix())).isWithin(0.01).of(500.0) }
    }

    @Test
    fun aHeightThatCannotBeConvertedIsLeftOut() {
        geoid.isLoaded = false
        geoid.fails = true

        assertThat(fix().elevationMeters).isNull()
        assertThat(fix().verticalAccuracyMeters).isNull()
        assertThat(fix().latitude).isEqualTo(47.71842)
    }
}
