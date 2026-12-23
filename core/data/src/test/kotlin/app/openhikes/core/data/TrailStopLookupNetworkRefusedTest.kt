package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchBox
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TileNetworkConditions
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailStopTrail
import app.openhikes.core.network.PlaceSquareDataSource
import app.openhikes.core.network.PlaceSquaresAnswer
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Trail Maker stop with networking refused, walked through every place its name is looked for in
 * the namer's order (place squares, the platform geocoder, the path, the height): nothing reaches the
 * geocoder, and the path is read from the device alone. Overpass has no way in: [LocalTrailStopGround]
 * holds no source that asks it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailStopLookupNetworkRefusedTest {
    private val geocoder = TestGeocoderBackend(addresses = listOf(thumseeAddress()))

    @Test
    fun anOfflineStopIsNamedWithoutTheGeocoderOrAGraphFromTheNetwork() = runTest {
        assertNothingLeavesWith(TileNetworkConditions(isOnline = false))
    }

    @Test
    fun aStopOnAMeteredNetworkUnderDataSaverIsNamedWithoutTheGeocoderOrAGraphFromTheNetwork() = runTest {
        assertNothingLeavesWith(TileNetworkConditions(isMetered = true, isDataSaverEnabled = true))
    }

    private suspend fun TestScope.assertNothingLeavesWith(conditions: TileNetworkConditions) {
        val io = UnconfinedTestDispatcher(testScheduler)
        val policy = TestTileNetworkPolicy(conditions)
        // What the place squares answer with networking refused: the server was not asked.
        val squares = RefusedPlaceSquares()
        val graph = FakeTrailGraphProvider(graph = null, cachedGraph = null)
        val elevation = FakeRouteElevationSource(isAvailable = false)
        val ground = LocalTrailStopGround(
            placeSquares = squares,
            trailGraphProvider = graph,
            elevationSource = elevation,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            ioDispatcher = io,
            defaultDispatcher = io
        )
        val stopSearch = AndroidStopPlaceSearchSource(
            context = ApplicationProvider.getApplicationContext<Context>(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            tileNetworkPolicy = policy,
            ioDispatcher = io,
            forwardGeocoder = geocoder,
            reverseGeocoder = geocoder
        )

        assertThat(ground.placeName(THUMSEE)).isNull()
        assertThat(stopSearch.reverseName(THUMSEE)).isNull()
        assertThat(ground.trail(THUMSEE)).isEqualTo(TrailStopTrail.Unread)
        assertThat(ground.height(THUMSEE)).isNull()

        assertThat(geocoder.reverseCoordinates).isEmpty()
        assertThat(geocoder.forwardQueries).isEmpty()
        assertThat(squares.keptSearches).isEqualTo(1)
        assertThat(graph.cachedGraphOnlyCalls).isEqualTo(1)
        assertThat(graph.assembledGraphCalls).isEqualTo(0)
        assertThat(graph.prefetchCalls).isEmpty()
    }

    private class RefusedPlaceSquares : PlaceSquareDataSource {
        var keptSearches = 0

        override suspend fun placesInBoxes(
            boxes: List<PlaceSearchBox>,
            symbols: Set<TrailPlaceSymbol>
        ): PlaceSquaresAnswer = PlaceSquaresAnswer.Unreachable(PlaceSearchOutage.OFFLINE)

        override suspend fun cachedPlacesNear(
            area: PlaceSearchArea,
            symbols: Set<TrailPlaceSymbol>,
            limit: Int
        ): List<TrailPoint> {
            keptSearches += 1
            return emptyList()
        }
    }
}
