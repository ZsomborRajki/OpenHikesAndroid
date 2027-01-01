package app.openhikes.core.common.elevation

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.testing.FakeGeoidModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeaLevelHeightsTest {
    private val geoid = FakeGeoidModel(seaLevelMeters = 45.0)

    private fun TestScope.heights() = SeaLevelHeights(geoid, this, StandardTestDispatcher(testScheduler))

    @Test
    fun aHeightAboveTheSeaIsTakenAtItsWordWithItsOwnAccuracy() = runTest {
        val gps = gps(seaLevel = 500.0, seaLevelAccuracy = 3.5)

        assertThat(heights().of(gps)).isEqualTo(SeaLevelHeight(500.0, 3.5))
        assertThat(heights().of(gps.copy(seaLevelAccuracyMeters = null))).isEqualTo(SeaLevelHeight(500.0, 3.0))
    }

    @Test
    fun aHeightAboveTheEllipsoidAloneIsConverted() = runTest {
        assertThat(heights().of(gps())).isEqualTo(SeaLevelHeight(500.0, 3.0))
        assertThat(heights().of(gps().copy(ellipsoidAccuracyMeters = null))).isEqualTo(SeaLevelHeight(500.0, null))
    }

    @Test
    fun untilTheMapIsReadFixesHaveNoHeightAndOneReadServesThemAll() = runTest {
        geoid.isLoaded = false
        val heights = heights()

        assertThat(heights.of(gps())).isNull()
        assertThat(heights.of(gps())).isNull()
        runCurrent()

        assertThat(geoid.loadCount).isEqualTo(1)
        assertThat(heights.of(gps())?.meters).isEqualTo(500.0)
    }

    @Test
    fun aMapThatCannotBeReadLeavesTheHeightOutAndIsAskedForAgain() = runTest {
        geoid.isLoaded = false
        geoid.fails = true
        val heights = heights()

        assertThat(heights.of(gps())).isNull()
        runCurrent()
        assertThat(heights.of(gps())).isNull()
        geoid.fails = false
        runCurrent()

        assertThat(heights.of(gps())?.meters).isEqualTo(500.0)
    }

    @Test
    fun aZeroThatStandsForNoAltitudeIsNeverTurnedIntoAHeight() = runTest {
        assertThat(heights().of(gps(ellipsoid = 0.0))).isNull()
        assertThat(heights().of(gps(ellipsoid = 0.0, seaLevel = -45.0))).isNull()
    }

    @Test
    fun aLocationWithoutAHeightOrWithoutAPlaceHasNone() = runTest {
        assertThat(heights().of(gps(ellipsoid = null))).isNull()
        assertThat(heights().of(gps(ellipsoid = Double.NaN))).isNull()
        assertThat(heights().of(gps().copy(latitude = Double.NaN))).isNull()
        assertThat(heights().of(gps().copy(longitude = 181.0))).isNull()
    }

    @Test
    fun aPointOfAnEarlierVersionIsConvertedUnlessItsHeightIsATrails() = runTest {
        geoid.isLoaded = false
        val point = RecordingPoint(47.0, 19.0, 1_000L, 4.0, elevationMeters = 545.0)

        assertThat(heights().ofEarlierVersion(point)).isEqualTo(500.0)
        assertThat(heights().ofEarlierVersion(point.copy(flags = RecordingPointFlags.CARRIED))).isEqualTo(545.0)
        assertThat(heights().ofEarlierVersion(point.copy(elevationMeters = null))).isNull()
        assertThat(heights().ofEarlierVersion(point.copy(elevationMeters = 0.0))).isNull()
        geoid.fails = true
        assertThat(heights().ofEarlierVersion(point)).isNull()
    }

    /** Android's converter is not only refused by the disk. */
    @Test
    fun aMapThatFailsInAnyOtherWayCostsTheHeightAlone() = runTest {
        val broken = object : GeoidModel {
            var loadCount = 0

            override fun loadedHeight(latitude: Double, longitude: Double): GeoidHeight? = null

            override fun loadHeight(latitude: Double, longitude: Double): GeoidHeight {
                loadCount += 1
                error("No such map")
            }
        }
        val heights = SeaLevelHeights(broken, this, StandardTestDispatcher(testScheduler))

        repeat(2) {
            assertThat(heights.of(gps())).isNull()
            runCurrent()
        }
        assertThat(broken.loadCount).isEqualTo(2)
        assertThat(heights.ofEarlierVersion(RecordingPoint(47.0, 19.0, 1_000L, 4.0, elevationMeters = 545.0))).isNull()
    }

    private fun gps(ellipsoid: Double? = 545.0, seaLevel: Double? = null, seaLevelAccuracy: Double? = null) = GpsHeight(
        latitude = 47.0,
        longitude = 19.0,
        ellipsoidMeters = ellipsoid,
        ellipsoidAccuracyMeters = 3.0,
        seaLevelMeters = seaLevel,
        seaLevelAccuracyMeters = seaLevelAccuracy
    )
}
