package app.openhikes.core.data

import app.openhikes.core.data.PhotoPlanTestFixture.Companion.T0
import app.openhikes.core.data.PhotoPlanTestFixture.Companion.timedRoute
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoSearchPlan
import app.openhikes.core.model.LibraryPhotoMatch
import app.openhikes.core.model.PhotoLibraryAsset
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.TrailWalkRecord
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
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
class DiscoveredPhotoFingerprintTest {
    private lateinit var fixture: PhotoPlanTestFixture
    private val initialRoute = timedRoute(longitude = 12.8000, elevationMeters = 500.0)

    @Before
    fun setUp() {
        fixture = PhotoPlanTestFixture()
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun elevationOnlyChangeDuringCopyKeepsTheMatchWithoutBuildingAnIndex() = runTest {
        val saved = discoverWhileEditing(StandardTestDispatcher(testScheduler)) { hikeId ->
            fixture.replaceRouteChunks(hikeId, timedRoute(longitude = 12.8000, elevationMeters = 900.0))
        }

        assertThat(saved?.assetLocalIdentifier).isEqualTo(ASSET_ID)
        assertThat(fixture.storedFileCount()).isEqualTo(1)
    }

    @Test
    fun geometryChangeDuringCopyRejectsTheMatchSoDiscoveryAsksAgain() = runTest {
        val saved = discoverWhileEditing(StandardTestDispatcher(testScheduler)) { hikeId ->
            fixture.replaceRouteChunks(hikeId, timedRoute(longitude = 12.9000))
        }

        assertThat(saved).isNull()
        assertThat(fixture.storedFileCount()).isEqualTo(0)
    }

    @Test
    fun pauseChangeDuringCopyRejectsTheMatchSoDiscoveryAsksAgain() = runTest {
        val saved = discoverWhileEditing(StandardTestDispatcher(testScheduler)) { hikeId ->
            fixture.replaceRouteChunks(
                hikeId,
                listOf(initialRoute[0], initialRoute[1].copy(boundary = RouteBoundary.PAUSED))
            )
        }

        assertThat(saved).isNull()
        assertThat(fixture.storedFileCount()).isEqualTo(0)
    }

    @Test
    fun walkCoverageChangeDuringCopyRejectsTheMatchSoDiscoveryAsksAgain() = runTest {
        val saved = discoverWhileEditing(StandardTestDispatcher(testScheduler)) { hikeId ->
            fixture.insertCoveringWalk(
                hikeId,
                id = "walk-discovery",
                routeRevision = TrailWalkRecord.routeRevision(initialRoute)
            )
        }

        assertThat(saved).isNull()
        assertThat(fixture.storedFileCount()).isEqualTo(0)
    }

    /**
     * Saves one discovered match pinned against [initialRoute] while [edit] changes the hike as
     * the original is copied, checks that no route index was built and that the library holds
     * exactly what was saved, and returns it.
     */
    private suspend fun discoverWhileEditing(
        dispatcher: CoroutineDispatcher,
        edit: suspend (HikeId) -> Unit
    ): HikePhoto? {
        var hikeId: HikeId? = null
        fixture.onWriteOriginal = { edit(requireNotNull(hikeId)) }
        val repo = fixture.createRepository(dispatcher)
        val targetId = fixture.saveRouteHike(repo, initialRoute)
        hikeId = targetId
        val coordinate = GeoCoordinate(47.7025, 12.8000)

        val saved = repo.addDiscoveredPhoto(
            hikeId = targetId,
            bytes = SeededPhotoGenerator.generateJpeg(1),
            match = LibraryPhotoMatch(
                asset = PhotoLibraryAsset(ASSET_ID, T0 + 150_000L, coordinate),
                coordinate = coordinate,
                evidence = PhotoMatchEvidence.TIME_AND_PLACE,
                secondsFromFix = 0.0
            ),
            expectedPlanFingerprint = HikePhotoSearchPlan.fingerprint(initialRoute, emptyList())
        ).getOrThrow()

        assertThat(fixture.planBuilds.get()).isEqualTo(0)
        assertThat(repo.observeHike(targetId).first()!!.photos.map { it.id })
            .containsExactlyElementsIn(listOfNotNull(saved?.id))
        return saved
    }

    private companion object {
        const val ASSET_ID = "discovered-asset"
    }
}
