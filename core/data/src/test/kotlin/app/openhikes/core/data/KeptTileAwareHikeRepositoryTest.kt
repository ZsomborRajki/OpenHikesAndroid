package app.openhikes.core.data

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The hike library letting go of the map tiles a hike kept once the hike no longer needs them. */
class KeptTileAwareHikeRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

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
        tiles.keep(hike.id, shared, TILE_BYTES)
        tiles.keep(hike.id, own, TILE_BYTES)
        tiles.keep(neighbor, shared, null)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles, LibraryStorage.Durable)

        assertThat(repository.deleteHike(hike.id).isSuccess).isTrue()

        assertThat(tiles.releasedHikes).containsExactly(hike.id)
        assertThat(tiles.read(shared)).isNotNull()
        assertThat(tiles.read(own)).isNull()
    }

    @Test
    fun aHikeThatFailsToDeleteKeepsItsTiles() = runTest {
        val tiles = FakeKeptTileStore()
        tiles.keep(hike.id, tileAt(47.0, 11.0), TILE_BYTES)
        val library = FakeHikeRepository(listOf(hike)).apply { nextDeleteFailure = IllegalStateException("disk") }
        val repository = KeptTileAwareHikeRepository(library, tiles, LibraryStorage.Durable)

        assertThat(repository.deleteHike(hike.id).isFailure).isTrue()

        assertThat(tiles.releasedHikes).isEmpty()
        assertThat(tiles.usage.value.tileCount(hike.id)).isEqualTo(1)
    }

    @Test
    fun aSavedRouteEditLetsGoOfTheTilesTheLineMovedAwayFrom() = runTest {
        val tiles = FakeKeptTileStore()
        val start = tileAt(47.0, 11.0)
        val cutEnd = tileAt(47.3, 11.0)
        tiles.keep(hike.id, start, TILE_BYTES)
        tiles.keep(hike.id, cutEnd, TILE_BYTES)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles, LibraryStorage.Durable)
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
        tiles.keep(hike.id, cutEnd, TILE_BYTES)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles, LibraryStorage.Durable)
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

    @Test
    fun aDeletedRecordingDraftLetsGoOfItsTiles() = runTest {
        val tiles = FakeKeptTileStore()
        val draft = hike.copy(isRecording = true)
        tiles.keep(draft.id, tileAt(47.0, 11.0), TILE_BYTES)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(draft)), tiles, LibraryStorage.Durable)

        assertThat(repository.deleteRecordingDraft(draft.id).isSuccess).isTrue()

        assertThat(tiles.releasedHikes).containsExactly(draft.id)
    }

    @Test
    fun deletingADraftThatIsNotOneOrIsNotThereLetsGoOfNothing() = runTest {
        val tiles = FakeKeptTileStore()
        tiles.keep(hike.id, tileAt(47.0, 11.0), TILE_BYTES)
        tiles.keep(neighbor, tileAt(47.3, 11.0), TILE_BYTES)
        val repository = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles, LibraryStorage.Durable)

        // The library answers success for both: a finished hike, and an id it does not hold.
        assertThat(repository.deleteRecordingDraft(hike.id).isSuccess).isTrue()
        assertThat(repository.deleteRecordingDraft(neighbor).isSuccess).isTrue()

        assertThat(tiles.releasedHikes).isEmpty()
        assertThat(tiles.usage.value.tileCount(hike.id)).isEqualTo(1)
        assertThat(tiles.usage.value.tileCount(neighbor)).isEqualTo(1)
    }

    @Test
    fun onATemporaryLaunchNothingIsLetGoOf() = runTest {
        val tiles = FakeKeptTileStore()
        val start = tileAt(47.0, 11.0)
        val cutEnd = tileAt(47.3, 11.0)
        tiles.keep(hike.id, start, TILE_BYTES)
        tiles.keep(hike.id, cutEnd, TILE_BYTES)
        val draft =
            Hike(id = HikeId("draft"), title = "Draft", distanceMeters = 0.0, dateEpochMillis = 0L, isRecording = true)
        tiles.keep(draft.id, start, null)
        // The stand-in holds what this launch added; the hikes on disk are not in it.
        val standIn = FakeHikeRepository(listOf(hike, draft))
        val temporary = LibraryStorage { LibraryStorageState.TEMPORARY }
        val repository = KeptTileAwareHikeRepository(standIn, tiles, temporary)
        val distances = RouteTrim.distances(route)
        val edited = EditedLine.build(
            whole = route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[1]),
            replacing = route
        )!!

        assertThat(repository.applyRouteEdit(hike.id, route, edited)).isInstanceOf(RouteEditOutcome.Saved::class.java)
        assertThat(repository.deleteRecordingDraft(draft.id).isSuccess).isTrue()
        assertThat(repository.deleteRecordingDraft(HikeId("kept-on-disk")).isSuccess).isTrue()
        assertThat(repository.deleteHike(hike.id).isSuccess).isTrue()

        assertThat(tiles.releasedHikes).isEmpty()
        assertThat(tiles.read(start)).isNotNull()
        assertThat(tiles.read(cutEnd)).isNotNull()
        assertThat(tiles.usage.value.tileCount(hike.id)).isEqualTo(2)
        assertThat(tiles.usage.value.tileCount(draft.id)).isEqualTo(1)
    }

    @Test
    fun aDeletedHikeForgetsWhatItsAllowanceRefusedItButNotOnATemporaryLaunch() = runTest {
        val tiles = FakeKeptTileStore(quotaLimit = { TILE_BYTES.size.toLong() })
        tiles.keep(neighbor, stadia(x = 1), TILE_BYTES)
        assertThat(tiles.keep(hike.id, stadia(x = 2), TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        val standIn = FakeHikeRepository(listOf(hike))
        val temporary = KeptTileAwareHikeRepository(standIn, tiles, LibraryStorage { LibraryStorageState.TEMPORARY })

        assertThat(temporary.deleteHike(hike.id).isSuccess).isTrue()

        // The stand-in's deletion says nothing about the hike on disk, which still misses that tile.
        assertThat(tiles.usage.value.refusedTileCount(hike.id, KeptTileQuota.STADIA)).isEqualTo(1)

        val durable = KeptTileAwareHikeRepository(FakeHikeRepository(listOf(hike)), tiles, LibraryStorage.Durable)
        assertThat(durable.deleteHike(hike.id).isSuccess).isTrue()

        assertThat(tiles.usage.value.refusedTileCount(hike.id, KeptTileQuota.STADIA)).isEqualTo(0)
        assertThat(tiles.usage.value.tileCount(neighbor)).isEqualTo(1)
    }

    @Test
    fun aChangeThatLandedLetsGoEvenWhenItsCallerIsCancelledMeanwhile() = runTest {
        val tiles = FileKeptTileStore(
            root = tempFolder.newFolder("kept"),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            freeBytes = { Long.MAX_VALUE },
            quotaLimit = { TILE_BYTES.size.toLong() }
        )
        val start = tileAt(47.0, 11.0)
        val cutEnd = tileAt(47.3, 11.0)
        tiles.keep(hike.id, start, TILE_BYTES)
        tiles.keep(hike.id, cutEnd, TILE_BYTES)
        val refusedNearTheStart = tileAt(47.0, 11.0, z = 15).copy(source = KeptTileSource.STADIA_OUTDOORS)
        tiles.keep(neighbor, stadia(x = 1), TILE_BYTES)
        assertThat(tiles.keep(hike.id, refusedNearTheStart, TILE_BYTES)).isEqualTo(KeepTileOutcome.REFUSED_BY_QUOTA)
        // The hiker leaves the screen that saved the change as it lands.
        val library = CancelsItsCallerOnceChanged(FakeHikeRepository(listOf(hike)))
        val repository = KeptTileAwareHikeRepository(library, tiles, LibraryStorage.Durable)
        val distances = RouteTrim.distances(route)
        val edited = EditedLine.build(
            whole = route,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[1]),
            replacing = route
        ) ?: error("No edited line")

        launch { repository.applyRouteEdit(hike.id, route, edited) }.join()

        assertThat(tiles.read(cutEnd)).isNull()
        assertThat(tiles.usage.value.tileCount(hike.id)).isEqualTo(1)
        assertThat(tiles.usage.value.refusedTileCount(hike.id, KeptTileQuota.STADIA)).isEqualTo(1)

        launch { repository.deleteHike(hike.id) }.join()

        assertThat(tiles.usage.value.tileCount(hike.id)).isEqualTo(0)
        assertThat(tiles.usage.value.refusedByHike).isEmpty()
    }

    /** A library whose route edits and deletions land, and then cancel whoever asked for them. */
    private class CancelsItsCallerOnceChanged(private val library: HikeRepository) : HikeRepository by library {
        override suspend fun applyRouteEdit(
            hikeId: HikeId,
            expectedCurrentRoute: List<RouteCoordinate>,
            edited: EditedLine
        ): RouteEditOutcome = library.applyRouteEdit(hikeId, expectedCurrentRoute, edited).also {
            currentCoroutineContext().cancel()
        }

        override suspend fun deleteHike(hikeId: HikeId): Result<Unit> =
            library.deleteHike(hikeId).also { currentCoroutineContext().cancel() }
    }

    private fun stadia(x: Int) = KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z = 15, x = x, y = 1)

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
