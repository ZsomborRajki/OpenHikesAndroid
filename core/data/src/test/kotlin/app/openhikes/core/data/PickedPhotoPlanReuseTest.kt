package app.openhikes.core.data

import app.openhikes.core.data.PhotoPlanTestFixture.Companion.T0
import app.openhikes.core.data.PhotoPlanTestFixture.Companion.createExifJpeg
import app.openhikes.core.data.PhotoPlanTestFixture.Companion.timedRoute
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkRecord
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PickedPhotoPlanReuseTest {
    private lateinit var fixture: PhotoPlanTestFixture

    @Before
    fun setUp() {
        fixture = PhotoPlanTestFixture()
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun tenPickedPhotosOnUnchangedHikeBuildOneIndexAndScopeIsNotAPermanentCache() = runTest {
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        val hikeId = fixture.saveRouteHike(repo, timedRoute())
        val uris = fixture.pickPhotos("photo", 10) { index -> T0 + index * 10_000L }

        val results = repo.addPickedPhotoUris(hikeId = hikeId, uriStrings = uris)

        assertThat(results).hasSize(10)
        assertThat(results.all { it.isSuccess }).isTrue()
        assertThat(results.map { it.getOrThrow().matchEvidence }).containsExactlyElementsIn(
            List(10) { PhotoMatchEvidence.TIME }
        )
        assertThat(fixture.planBuilds.get()).isEqualTo(1)

        // A later selection builds its own plan rather than reading a permanent cache.
        val nextUri = fixture.pickPhotos("later", 1) { T0 + 110_000L }
        val secondSelection = repo.addPickedPhotoUris(hikeId = hikeId, uriStrings = nextUri)

        assertThat(secondSelection.single().isSuccess).isTrue()
        assertThat(fixture.planBuilds.get()).isEqualTo(2)
    }

    @Test
    fun placeOnlySelectionBuildsNoIndex() = runTest {
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        val hikeId = fixture.saveRouteHike(repo, timedRoute())
        val placeSpot = GeoCoordinate(47.7010, 12.8010)
        repo.addPlace(
            hikeId,
            TrailPoint(id = "place-1", hikeId = hikeId, coordinate = placeSpot, name = "Hut")
        ).getOrThrow()
        val uris = fixture.pickPhotos("place-photo", 5) { index -> T0 + index * 10_000L }

        val results = repo.addPickedPhotoUris(
            hikeId = hikeId,
            uriStrings = uris,
            placeId = "place-1",
            fallbackCoordinate = { placeSpot }
        )

        assertThat(results).hasSize(5)
        assertThat(results.all { it.isSuccess }).isTrue()
        assertThat(results.map { it.getOrThrow().placeId }).containsExactlyElementsIn(List(5) { "place-1" })
        assertThat(fixture.planBuilds.get()).isEqualTo(0)
    }

    @Test
    fun geometryChangeDuringCopyRebuildsPlanAndPinsNextPhotoOnNewRoute() = runTest {
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        fixture.onWriteOriginal = {
            if (writes.incrementAndGet() == 2) {
                fixture.replaceRouteChunks(requireNotNull(hikeId), timedRoute(longitude = 12.9000))
            }
        }
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        hikeId = fixture.saveRouteHike(repo, timedRoute(longitude = 12.8000))
        val uris = fixture.pickPhotos("geom", 3) { T0 + 150_000L }

        val results = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris)

        val photos = results.map { it.getOrThrow() }
        assertThat(photos[0].coordinate!!.longitude).isWithin(1e-4).of(12.8000)
        assertThat(photos[1].coordinate!!.longitude).isWithin(1e-4).of(12.9000)
        assertThat(photos[2].coordinate!!.longitude).isWithin(1e-4).of(12.9000)
        assertThat(fixture.planBuilds.get()).isEqualTo(2)
    }

    @Test
    fun routeEditAfterTheRouteWasReadPlacesThePhotoAgainBeforeItIsSaved() = runTest {
        var hikeId: HikeId? = null
        // The route is edited after the build read it and before the photo row is written.
        fixture.beforePlanBuild = {
            if (fixture.planBuilds.get() == 0) {
                runBlocking { fixture.replaceRouteChunks(requireNotNull(hikeId), timedRoute(longitude = 12.9000)) }
            }
        }
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        hikeId = fixture.saveRouteHike(repo, timedRoute(longitude = 12.8000))
        val uris = fixture.pickPhotos("late-edit", 2) { T0 + 150_000L }

        val results = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris)

        val photos = results.map { it.getOrThrow() }
        assertThat(photos[0].coordinate!!.longitude).isWithin(1e-4).of(12.9000)
        assertThat(photos[1].coordinate!!.longitude).isWithin(1e-4).of(12.9000)
        assertThat(fixture.planBuilds.get()).isEqualTo(2)
        assertThat(fixture.storedFileCount()).isEqualTo(2)
    }

    @Test
    fun routeThatKeepsChangingFailsThePhotoWithoutLeavingItsFile() = runTest {
        var hikeId: HikeId? = null
        fixture.beforePlanBuild = {
            val longitude = 12.9000 + fixture.planBuilds.get() * 0.01
            runBlocking { fixture.replaceRouteChunks(requireNotNull(hikeId), timedRoute(longitude = longitude)) }
        }
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        hikeId = fixture.saveRouteHike(repo, timedRoute(longitude = 12.8000))
        val uris = fixture.pickPhotos("restless", 1) { T0 + 150_000L }

        val result = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris).single()

        assertThat(result.isFailure).isTrue()
        assertThat(repo.observeHike(requireNotNull(hikeId)).first()!!.photos).isEmpty()
        assertThat(fixture.storedFileCount()).isEqualTo(0)
    }

    @Test
    fun pauseBoundaryChangeDuringCopyRebuildsPlanAndRespectsPauseGap() = runTest {
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        val unpaused = listOf(
            RouteCoordinate(47.7000, 12.8000, elevationMeters = 500.0, timestampEpochMillis = T0),
            RouteCoordinate(47.7010, 12.8000, elevationMeters = 520.0, timestampEpochMillis = T0 + 60_000L),
            RouteCoordinate(47.7050, 12.8000, elevationMeters = 600.0, timestampEpochMillis = T0 + 180_000L)
        )
        val paused = listOf(
            unpaused[0],
            unpaused[1],
            unpaused[2].copy(boundary = RouteBoundary.PAUSED)
        )
        fixture.onWriteOriginal = {
            if (writes.incrementAndGet() == 2) fixture.replaceRouteChunks(requireNotNull(hikeId), paused)
        }
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        hikeId = fixture.saveRouteHike(repo, unpaused)
        val uris = fixture.pickPhotos("pause", 2) { T0 + 110_000L }

        val results = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris)

        val photos = results.map { it.getOrThrow() }
        // Without a pause, T0 + 110s interpolates between 47.7010 and 47.7050 (~47.7027).
        assertThat(photos[0].coordinate!!.latitude).isWithin(1e-4).of(47.70267)
        // With PAUSED on the third fix, placement refuses to interpolate across the pause and snaps to 47.7010.
        assertThat(photos[1].coordinate!!.latitude).isWithin(1e-6).of(47.7010)
        assertThat(fixture.planBuilds.get()).isEqualTo(2)
    }

    @Test
    fun walkCoverageChangeDuringCopyRebuildsPlanAndPinsNextPhotoViaWalk() = runTest {
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        val untimedRoute = listOf(
            RouteCoordinate(47.7000, 12.8000),
            RouteCoordinate(47.7050, 12.8000)
        )
        fixture.onWriteOriginal = {
            if (writes.incrementAndGet() == 2) {
                fixture.insertCoveringWalk(
                    requireNotNull(hikeId),
                    id = "walk-mid-copy",
                    routeRevision = TrailWalkRecord.routeRevision(untimedRoute)
                )
            }
        }
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        hikeId = fixture.saveRouteHike(repo, untimedRoute)
        val fallback = GeoCoordinate(47.6900, 12.7900)
        val uris = fixture.pickPhotos("walk", 2) { T0 + 300_000L }

        val results = repo.addPickedPhotoUris(
            hikeId = requireNotNull(hikeId),
            uriStrings = uris,
            fallbackCoordinate = { fallback }
        )

        val photos = results.map { it.getOrThrow() }
        assertThat(photos[0].matchEvidence).isNull()
        assertThat(photos[0].coordinate).isEqualTo(fallback)
        assertThat(photos[1].matchEvidence).isEqualTo(PhotoMatchEvidence.WALK)
        assertThat(photos[1].coordinate!!.latitude).isWithin(1e-3).of(47.7025)
        assertThat(fixture.planBuilds.get()).isEqualTo(2)
    }

    @Test
    fun elevationOnlyChangeDuringCopyDoesNotRebuildPlan() = runTest {
        val writes = AtomicInteger(0)
        var hikeId: HikeId? = null
        fixture.onWriteOriginal = {
            if (writes.incrementAndGet() == 2) {
                fixture.replaceRouteChunks(requireNotNull(hikeId), timedRoute(elevationMeters = 900.0))
            }
        }
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        hikeId = fixture.saveRouteHike(repo, timedRoute(elevationMeters = 500.0))
        val uris = fixture.pickPhotos("elev", 3) { index -> T0 + index * 30_000L }

        val results = repo.addPickedPhotoUris(hikeId = requireNotNull(hikeId), uriStrings = uris)

        assertThat(results).hasSize(3)
        assertThat(results.all { it.isSuccess }).isTrue()
        assertThat(fixture.planBuilds.get()).isEqualTo(1)
    }

    @Test
    fun selectionPreservesCancellationAndDeduplication() = runTest {
        val repo = fixture.createRepository(StandardTestDispatcher(testScheduler))
        val hikeId = fixture.saveRouteHike(repo, timedRoute())
        val specs = listOf(
            "content://picker/c-1" to "dup-asset-1",
            "content://picker/c-2" to "dup-asset-1",
            "content://picker/c-3" to "unique-asset-2",
            "content://picker/c-4" to "cancelled-asset-3",
            "content://picker/c-5" to "cancelled-asset-4"
        )
        specs.forEachIndexed { index, (uri, assetId) ->
            fixture.fileIo.pickedByUri[uri] = PickedImagePayload(
                bytes = createExifJpeg(seed = index + 1, capturedAtEpochMillis = T0 + (index + 1) * 10_000L),
                assetLocalIdentifier = assetId
            )
        }
        var seen = 0

        val results = repo.addPickedPhotoUris(
            hikeId = hikeId,
            uriStrings = specs.map { it.first },
            shouldContinue = { seen++ < 3 }
        )

        assertThat(results).hasSize(3)
        assertThat(results[0].getOrThrow().id).isEqualTo(results[1].getOrThrow().id)
        assertThat(repo.observeHike(hikeId).first()!!.photos.map { it.assetLocalIdentifier })
            .containsExactly("dup-asset-1", "unique-asset-2")
        assertThat(fixture.planBuilds.get()).isEqualTo(1)
        assertThat(fixture.storedFileCount()).isEqualTo(2)
    }
}
