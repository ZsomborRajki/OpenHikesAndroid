package app.openhikes.core.data

import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The hike library letting go of the map tiles a hike kept once the hike no longer needs them. */
class KeptTileAwareHikeRepositoryTest {
    private val route = listOf(
        RouteCoordinate(47.0, 11.0),
        RouteCoordinate(47.1, 11.0),
        RouteCoordinate(47.2, 11.0),
        RouteCoordinate(47.3, 11.0)
    )
    private val hike =
        Hike(id = HikeId("ridge"), title = "Ridge", distanceMeters = 33_000.0, dateEpochMillis = 0L, route = route)
    private val neighbor = HikeId("neighbor")

    @Test
    fun deletingAHikeLetsGoOfItsTilesButNotThoseAnotherHikeKeeps() = runTest {
        val tiles = FakeKeptTileStore()
        val shared = tileAt(47.0, 11.0)
        val own = tileAt(47.3, 11.0)
        tiles.keep(hike.id, shared, TILE_BYTES, replacesStoredBytes = false)
        tiles.keep(hike.id, own, TILE_BYTES, replacesStoredBytes = false)
        tiles.keep(neighbor, shared, null, replacesStoredBytes = false)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles)

        assertThat(repository.deleteHike(hike.id).isSuccess).isTrue()

        assertThat(tiles.releasedHikes).containsExactly(hike.id)
        assertThat(tiles.read(shared)).isNotNull()
        assertThat(tiles.read(own)).isNull()
    }

    @Test
    fun aHikeThatFailsToDeleteKeepsItsTiles() = runTest {
        val tiles = FakeKeptTileStore()
        tiles.keep(hike.id, tileAt(47.0, 11.0), TILE_BYTES, replacesStoredBytes = false)
        val library = FakeHikeRepository(listOf(hike)).apply { nextDeleteFailure = IllegalStateException("disk") }
        val repository = KeptTileAwareHikeRepository(library, tiles)

        assertThat(repository.deleteHike(hike.id).isFailure).isTrue()

        assertThat(tiles.releasedHikes).isEmpty()
        assertThat(tiles.usage.value.tileCount(hike.id)).isEqualTo(1)
    }

    @Test
    fun aSavedRouteEditLetsGoOfTheTilesTheLineMovedAwayFrom() = runTest {
        val tiles = FakeKeptTileStore()
        val start = tileAt(47.0, 11.0)
        val cutEnd = tileAt(47.3, 11.0)
        tiles.keep(hike.id, start, TILE_BYTES, replacesStoredBytes = false)
        tiles.keep(hike.id, cutEnd, TILE_BYTES, replacesStoredBytes = false)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles)
        val distances = RouteTrim.distances(route)
        val edited = EditedLine.build(
            whole = route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[1]),
            replacing = route
        )!!

        assertThat(repository.applyRouteEdit(hike.id, route, edited)).isInstanceOf(RouteEditOutcome.Saved::class.java)

        assertThat(tiles.read(start)).isNotNull()
        assertThat(tiles.read(cutEnd)).isNull()
        assertThat(tiles.usage.value.tileCount(hike.id)).isEqualTo(1)
    }

    @Test
    fun aRefusedRouteEditKeepsEveryTile() = runTest {
        val tiles = FakeKeptTileStore()
        val cutEnd = tileAt(47.3, 11.0)
        tiles.keep(hike.id, cutEnd, TILE_BYTES, replacesStoredBytes = false)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles)
        val distances = RouteTrim.distances(route)
        val edited = EditedLine.build(
            whole = route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[1]),
            replacing = route
        )!!

        val outcome = repository.applyRouteEdit(hike.id, expectedCurrentRoute = route.drop(1), edited = edited)

        assertThat(outcome).isInstanceOf(RouteEditOutcome.Refused::class.java)
        assertThat(tiles.read(cutEnd)).isNotNull()
    }

    private fun tileAt(latitude: Double, longitude: Double, z: Int = 14): KeptTileKey {
        val n = (1 shl z).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = latitude * PI / 180.0
        val y = floor((1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * n).toInt()
        return KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z, x, y)
    }

    private companion object {
        val TILE_BYTES = byteArrayOf(1, 2, 3, 4)
    }
}
