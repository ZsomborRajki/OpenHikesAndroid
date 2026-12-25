package app.openhikes.feature.community

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeLandings
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A community trail on a launch that cannot say whether the hiker saved it already. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityTrailPreviewTemporaryLibraryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val trail = CommunityTestFixtures.almbachklammTrail()

    @Test
    fun aLibraryThatCouldNotBeOpenedCannotSayWhetherTheTrailIsSaved() = runTest {
        previewViewModel(LibraryStorageState.TEMPORARY).uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.phase).isEqualTo(CommunityPreviewPhase.LOADED)
            assertThat(state.isLibraryUnavailable).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anOpenLibraryCan() = runTest {
        previewViewModel(LibraryStorageState.DURABLE).uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.phase).isEqualTo(CommunityPreviewPhase.LOADED)
            assertThat(state.isLibraryUnavailable).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun TestScope.previewViewModel(library: LibraryStorageState): CommunityTrailPreviewViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = mainDispatcherRule.testDispatcher
        val scope: CoroutineScope = backgroundScope
        val trails = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(listOf(trail)),
            byRelationId = mapOf(trail.relationId to trail)
        )
        val photos = FakeCommonsPhotoSource()
        val stagingManager = CommunityStagingManager(context, dispatcher)
        val hikes = FakeHikeRepository()
        return CommunityTrailPreviewViewModel(
            listingId = trail.listingId,
            context = context,
            sessionStore = CommunitySessionStore(
                context = context,
                curatedTrailSource = trails,
                commonsPhotoSource = photos,
                stopPlaceSearchSource = NoStopPlaces,
                stagingManager = stagingManager,
                mapCameraTracker = MapCameraTracker().apply {
                    update(MapCameraState(center = trail.pinCoordinate, zoom = 12.5))
                },
                communityOverlayState = CommunityOverlayState(),
                applicationScope = scope,
                defaultDispatcher = dispatcher
            ),
            curatedTrailSource = trails,
            commonsPhotoSource = photos,
            stagingManager = stagingManager,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            routeElevationSource = FakeRouteElevationSource(cannedHeights = listOf(560.0, 620.0, 710.0, 640.0, 565.0)),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            trailSaver = CommunityTrailSaver(hikes, FakeHikeLandings(), scope),
            applicationScope = scope,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            libraryStorage = LibraryStorage { library }
        )
    }

    private object NoStopPlaces : StopPlaceSearchSource {
        override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer =
            TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = null

        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = null
    }
}
