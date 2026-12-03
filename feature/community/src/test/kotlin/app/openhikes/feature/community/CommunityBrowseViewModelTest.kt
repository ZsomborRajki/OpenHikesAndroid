package app.openhikes.feature.community

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityBrowseViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun loadsListingsPublishesMapOverlayFiltersSearchAndClearsOnStop() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trails = listOf(CommunityTestFixtures.almbachklammTrail(), CommunityTestFixtures.gruensteinTrail())
        val curatedSource = FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(trails))
        val samplePhotos = CommunityTestFixtures.sampleCommonsPhotos()
        val clusteredExtra = samplePhotos.first().copy(id = "commons:9009", pageId = 9009)
        val commonsSource = FakeCommonsPhotoSource(areaPhotos = samplePhotos + clusteredExtra)
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val overlayState = CommunityOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = curatedSource,
            commonsPhotoSource = commonsSource,
            stopPlaceSearchSource = stubStopPlaceSearchSource("Berchtesgaden"),
            stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
            mapCameraTracker = cameraTracker,
            communityOverlayState = overlayState,
            applicationScope = sessionScope.backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val viewModel = CommunityBrowseViewModel(
            sessionStore = sessionStore,
            curatedTrailSource = curatedSource,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapCameraTracker = cameraTracker
        )
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }

        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        assertThat(state.areaName).isEqualTo("Berchtesgaden")
        assertThat(state.listings.map { it.title }).containsExactly("Almbachklamm Trail", "Grünstein Ridge").inOrder()
        assertThat(overlayState.overlay.value?.pins).hasSize(2)
        assertThat(overlayState.overlay.value?.areaPhotoGroups).hasSize(2)

        viewModel.onSearchQueryChanged("Almbach")
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.matchingListings.map { it.title }).containsExactly("Almbachklamm Trail")

        sessionStore.stopBrowsing()
        advanceUntilIdle()
        assertThat(overlayState.overlay.value).isNull()
        collector.cancel()
    }

    @Test
    fun outageProducesFailedPhaseAndDismissibleNoticeAndRetriesCleanly() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
        )
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val overlayState = CommunityOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = curatedSource,
            commonsPhotoSource = FakeCommonsPhotoSource(),
            stopPlaceSearchSource = stubStopPlaceSearchSource(null),
            stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
            mapCameraTracker = cameraTracker,
            communityOverlayState = overlayState,
            applicationScope = sessionScope.backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val viewModel = CommunityBrowseViewModel(
            sessionStore = sessionStore,
            curatedTrailSource = curatedSource,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapCameraTracker = cameraTracker
        )
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }

        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        assertThat(viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.FAILED)
        assertThat(viewModel.uiState.value.failureOutage).isEqualTo(CuratedTrailOutage.OFFLINE)
        assertThat(overlayState.overlay.value?.searchPill?.notice).isEqualTo(CuratedTrailNotice.Offline)

        sessionStore.dismissNotice()
        sessionScope.advanceUntilIdle()
        assertThat(overlayState.overlay.value?.searchPill?.notice).isNull()

        curatedSource.trailsOutcome = CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.almbachklammTrail()))
        viewModel.onRetry()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        assertThat(viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        assertThat(viewModel.uiState.value.listings).hasSize(1)
        collector.cancel()
    }

    private fun stubStopPlaceSearchSource(areaName: String?): StopPlaceSearchSource = object : StopPlaceSearchSource {
        override suspend fun search(query: String, biasBounds: GeoBoundingBox?): Result<List<TrailStopSearchResult>> =
            Result.success(emptyList())

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = areaName

        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = areaName
    }
}
