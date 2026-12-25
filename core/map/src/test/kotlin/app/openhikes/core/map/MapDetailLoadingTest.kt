package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.maplibre.compose.sources.GeometryTileProvider
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

@OptIn(ExperimentalCoroutinesApi::class)
class MapDetailLoadingTest {
    private val clock = TestClock()
    private val details = MapDetailLoading(clock)
    private val tile = TileCoordinate(zoomLevel = 11, x = 1_100, y = 700)
    private val loaded = mutableListOf<TileCoordinate>()
    private val vector = details.schedule(
        VectorTileProvider {
            loaded += it
            byteArrayOf(1)
        }
    )

    @Test
    fun aSlowPanAcrossTheDateLineAndZoomingInPlaceNeverWait() = runTest {
        moveTo(179.999)
        moveTo(-179.999)
        vector.loadTile(tile)
        moveTo(-179.999, zoom = 16.0)
        vector.loadTile(tile)
        assertThat(testScheduler.currentTime).isEqualTo(0)
        assertThat(loaded).containsExactly(tile, tile)
    }

    @Test
    fun theSameTravelAtAHigherZoomMovesQuicklyAndSlowingReleasesTheTile() = runTest {
        moveTo(179.999, zoom = 16.0)
        moveTo(-179.999, zoom = 16.0)
        val waiting = async { vector.loadTile(tile) }
        runCurrent()
        assertThat(loaded).isEmpty()
        moveTo(-179.99899, zoom = 16.0)
        assertThat(waiting.await()).isEqualTo(byteArrayOf(1))
        assertThat(testScheduler.currentTime).isEqualTo(0)
    }

    @Test
    fun easingBetweenSwipesDoesNotStartEveryWaitingTile() = runTest {
        moveTo(12.8)
        moveTo(13.0)
        val waiting = async { vector.loadTile(tile) }
        runCurrent()
        // About 15 dp in 32 ms. A drag at this speed alone would never defer a tile.
        moveTo(13.005)
        runCurrent()
        assertThat(loaded).isEmpty()
        moveTo(13.006)
        waiting.await()
        assertThat(testScheduler.currentTime).isEqualTo(0)
    }

    @Test
    fun aTileThatFliesPastIsNeverBuiltAndTheDestinationStartsOnStop() = runTest {
        moveTo(12.8)
        moveTo(13.0)
        val passing = async { vector.loadTile(tile) }
        val destination = tile.copy(x = tile.x + 1)
        val routes = details.schedule(
            GeometryTileProvider {
                loaded += it
                HikingRoutesTileFeatures.EMPTY
            }
        )
        val landing = async { routes.loadTile(destination) }
        runCurrent()
        assertThat(loaded).isEmpty()
        passing.cancelAndJoin()
        details.onCameraStopped()
        landing.await()
        assertThat(loaded).containsExactly(destination)
        assertThat(testScheduler.currentTime).isEqualTo(0)
    }

    @Test
    fun aContinuousFlingCannotStarveATileThatStaysInView() = runTest {
        moveTo(12.8)
        moveTo(13.0)
        val waiting = async { vector.loadTile(tile) }
        advanceTimeBy(649)
        assertThat(loaded).isEmpty()
        waiting.await()
        assertThat(testScheduler.currentTime).isEqualTo(650)
        assertThat(loaded).containsExactly(tile)
    }

    private fun moveTo(longitude: Double, zoom: Double = 11.0) {
        clock.advanceMonotonicBy(Duration.ofMillis(32))
        details.onCameraChanged(MapCameraState(center = GeoCoordinate(0.0, longitude), zoom = zoom))
    }
}
