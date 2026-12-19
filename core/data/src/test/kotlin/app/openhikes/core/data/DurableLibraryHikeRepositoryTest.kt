package app.openhikes.core.data

import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.storage.LibraryUnavailableException
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CommunityOrigin
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.SharedHikeFixtures
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * On a launch whose library could not be opened, no hike is added: one imported, kept from a link,
 * added from the community trails, drawn, or recorded on a paired watch would look saved and be
 * gone at the next launch.
 */
@RunWith(RobolectricTestRunner::class)
class DurableLibraryHikeRepositoryTest {
    private val library = FakeHikeRepository()
    private val route = listOf(RouteCoordinate(47.67, 13.01), RouteCoordinate(47.68, 13.02))
    private val sharedHike = (
        SharedHikeDocument.read(SharedHikeFixtures.goldenText(SharedHikeFixtures.THUMSEE_WALK))
            as SharedHikeDocumentRead.Read
        ).hike
    private val watchWalk = PreparedRecording(
        route = route,
        distanceMeters = 1_500.0,
        routeLengthMeters = 1_500.0,
        recordedSeconds = 1_200.0,
        elevationGainMeters = null,
        elevationLossMeters = null,
        startedAtEpochMillis = 0L
    )
    private val listing = CommunityListing(
        id = "listing-1",
        origin = CommunityOrigin.CURATED,
        title = "Thumsee",
        distanceMeters = 1_500.0,
        trailhead = GeoCoordinate(47.67, 13.01),
        route = route
    )

    @Test
    fun aTemporaryLaunchImportsNoGpxFileAndSaysWhy() = runTest {
        val repository = repository(LibraryStorageState.TEMPORARY)
        library.registerUriPayload("content://hike.gpx", TestFixtures.thumseeLoopFastGpxBytes(), "hike.gpx")

        val results = listOf(
            repository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes(), "hike.gpx", GpxTrackChooser.EveryTrack),
            repository.importGpxUri("content://hike.gpx", GpxTrackChooser.EveryTrack),
            repository.importIncomingGpxUri("content://hike.gpx", true, GpxTrackChooser.EveryTrack)
        )

        assertThat(results).containsExactly(
            GpxImportResult.Failure(GpxImportFailure.LIBRARY_UNAVAILABLE),
            GpxImportResult.Failure(GpxImportFailure.LIBRARY_UNAVAILABLE),
            GpxImportResult.Failure(GpxImportFailure.LIBRARY_UNAVAILABLE)
        )
        assertThat(library.hikes.first()).isEmpty()
    }

    @Test
    fun aTemporaryLaunchKeepsNoSharedCommunityOrDrawnHike() = runTest {
        val repository = repository(LibraryStorageState.TEMPORARY)

        val shared = repository.saveSharedHike(sharedHike, HikeId("shared"), 0L)
        val community = repository.importCommunityTrail(listing, route)
        val drawn = repository.saveDrawnTrail("Drawn", 1_500.0, route, 0L)
        val watch = repository.saveWatchWalk(HikeId("watch"), "Watch Hike", 0L, 1_200_000L, watchWalk)

        assertThat(watch.exceptionOrNull()).isInstanceOf(LibraryUnavailableException::class.java)
        assertThat(shared.exceptionOrNull()).isInstanceOf(LibraryUnavailableException::class.java)
        assertThat(community.exceptionOrNull()).isInstanceOf(LibraryUnavailableException::class.java)
        assertThat(drawn.exceptionOrNull()).isInstanceOf(LibraryUnavailableException::class.java)
        assertThat(library.hikes.first()).isEmpty()
    }

    @Test
    fun aDurableLaunchAddsEachOne() = runTest {
        val repository = repository(LibraryStorageState.DURABLE)

        val imported = repository.importGpxBytes(
            TestFixtures.thumseeLoopFastGpxBytes(),
            "hike.gpx",
            GpxTrackChooser.EveryTrack
        )
        assertThat(imported).isInstanceOf(GpxImportResult.Success::class.java)
        assertThat(repository.saveSharedHike(sharedHike, HikeId("shared"), 0L).isSuccess).isTrue()
        assertThat(repository.importCommunityTrail(listing, route).isSuccess).isTrue()
        assertThat(repository.saveDrawnTrail("Drawn", 1_500.0, route, 0L).isSuccess).isTrue()
        assertThat(
            repository.saveWatchWalk(HikeId("watch"), "Watch Hike", 0L, 1_200_000L, watchWalk).isSuccess
        ).isTrue()

        assertThat(library.hikes.first()).hasSize(5)
    }

    private fun repository(state: LibraryStorageState) = DurableLibraryHikeRepository(
        library = library,
        libraryStorage = LibraryStorage { state }
    )
}
