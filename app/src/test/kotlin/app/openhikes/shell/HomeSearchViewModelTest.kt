package app.openhikes.shell

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakeMapPlaceSearchSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.feature.community.CommunityTitleSearchController
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HomeSearchViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val berchtesgaden = MapPlaceSuggestion(
        id = "p-berchtesgaden",
        title = "Berchtesgaden",
        subtitle = "Bavaria, Germany",
        coordinate = GeoCoordinate(47.6302, 13.0018),
        bounds = GeoBoundingBox(47.600, 12.960, 47.660, 13.045),
        suggestedZoom = MapPlaceSuggestion.CITY_PLACE_ZOOM
    )
    private val watzmann = MapPlaceSuggestion(
        id = "p-watzmann",
        title = "Watzmann",
        subtitle = "Berchtesgaden Alps",
        coordinate = GeoCoordinate(47.5546, 12.9221),
        suggestedZoom = MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
    )

    @Test
    fun ranksHikesStreamsCommunityAndPlaceMatchesAndSuppressesCommittedEcho() = runTest {
        val harness = createHarness(
            hikes = listOf(
                sampleHike("h-1", "Zermatt Ridge"),
                sampleHike("h-2", "Ridge Loop")
            ),
            places = listOf(berchtesgaden, watzmann)
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("ridge")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)

        assertThat(harness.viewModel.uiState.value.matchingHikes.map { it.displayTitle })
            .containsExactly("Ridge Loop", "Zermatt Ridge")
            .inOrder()
        assertThat(harness.viewModel.uiState.value.matchingCommunityListings.map { it.title })
            .containsExactly("Grünstein Ridge")

        harness.viewModel.onQueryChanged("Berchtes")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(berchtesgaden)
        val suggestCountBeforePick = harness.placeSource.suggestRequests.size

        var updatedText = ""
        var framed = false
        harness.viewModel.onSelectPlace(
            place = berchtesgaden,
            onUpdateSearchText = { updatedText = it },
            onPlaceFramed = { framed = true }
        )
        // Echo from writing the tapped place's title back into the search field must not re-query.
        harness.viewModel.onQueryChanged(updatedText)
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)

        assertThat(updatedText).isEqualTo("Berchtesgaden")
        assertThat(framed).isTrue()
        assertThat(harness.placeSource.suggestRequests.size).isEqualTo(suggestCountBeforePick)
        assertThat(harness.claimCoordinator.pendingCameraCommand.value)
            .isInstanceOf(MapCameraCommand.FitBounds::class.java)
        assertThat(harness.weatherRepository.focusedPlaces)
            .containsExactly(berchtesgaden.bounds!!.center to "Berchtesgaden")
        collector.cancel()
    }

    @Test
    fun submitQueryResolvesPointPlaceFocusesWeatherAndSurfacesFailures() = runTest {
        val harness = createHarness(places = listOf(watzmann))
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        var framed = false
        harness.viewModel.onSubmitQuery("Watzmann", onPlaceFramed = { framed = true })
        harness.advanceAll(50L)

        assertThat(framed).isTrue()
        val cameraCommand = harness.claimCoordinator.pendingCameraCommand.value
        assertThat(cameraCommand).isInstanceOf(MapCameraCommand.MoveTo::class.java)
        assertThat((cameraCommand as MapCameraCommand.MoveTo).center).isEqualTo(watzmann.coordinate)
        assertThat(cameraCommand.zoom).isEqualTo(watzmann.suggestedZoom)
        assertThat(harness.weatherRepository.focusedPlaces).containsExactly(watzmann.coordinate to "Watzmann")

        harness.placeSource.forcedFailure = MapSearchFailureReason.OFFLINE
        harness.viewModel.onSubmitQuery("Budapest", onPlaceFramed = {})
        harness.advanceAll(50L)
        assertThat(harness.viewModel.uiState.value.searchFailure)
            .isEqualTo(MapSearchFailure(MapSearchFailureReason.OFFLINE))

        harness.viewModel.onDismissSearchFailure()
        harness.advanceAll(10L)
        assertThat(harness.viewModel.uiState.value.searchFailure).isNull()
        collector.cancel()
    }

    @Test
    fun selectingHikeClearsSearchAndSelectingCommunityListingOpensSavedOrPreview() = runTest {
        val trail = CommunityTestFixtures.almbachklammTrail()
        val importedHike = sampleHike("h-imported", trail.title, importedFromListingId = trail.listingId)
        val harness = createHarness(hikes = listOf(importedHike))
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("Almbach")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)

        var openedSavedId: HikeId? = null
        var openedPreviewId: String? = null
        harness.viewModel.onSelectCommunityListing(
            listing = trail.toListing(),
            onOpenSavedHike = { openedSavedId = it },
            onOpenPreview = { openedPreviewId = it }
        )
        assertThat(openedSavedId).isEqualTo(importedHike.id)
        assertThat(openedPreviewId).isNull()

        val unsavedTrail = CommunityTestFixtures.gruensteinTrail()
        harness.viewModel.onSelectCommunityListing(
            listing = unsavedTrail.toListing(),
            onOpenSavedHike = { openedSavedId = it },
            onOpenPreview = { openedPreviewId = it }
        )
        assertThat(openedPreviewId).isEqualTo(unsavedTrail.listingId)

        var cleared = false
        var openedHike: HikeId? = null
        harness.viewModel.onSelectHike(
            hikeId = importedHike.id,
            onClearSearch = { cleared = true },
            onOpenHike = { openedHike = it },
            onOpenRecording = {}
        )
        harness.advanceAll(10L)
        assertThat(cleared).isTrue()
        assertThat(openedHike).isEqualTo(importedHike.id)
        assertThat(harness.viewModel.uiState.value.query).isEmpty()
        collector.cancel()
    }

    @Test
    fun refocusAfterPanRequeriesCommunityTitlesForNewMapArea() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("Ridge")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.curatedSource.requestedTitleAreas).hasSize(1)

        // Refocus over the same map asks nothing more.
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Ridge")
        harness.advanceAll(10L)
        assertThat(harness.curatedSource.requestedTitleAreas).hasSize(1)

        // Panning to a new valley and refocusing asks again around the new center.
        val movedCenter = GeoCoordinate(47.497, 19.040)
        harness.cameraTracker.update(MapCameraState(center = movedCenter, zoom = 12.0))
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Ridge")
        harness.advanceAll(10L)
        assertThat(harness.curatedSource.requestedTitleAreas).hasSize(2)
        assertThat(harness.curatedSource.requestedTitleAreas.last()?.center).isEqualTo(movedCenter)
        collector.cancel()
    }

    private fun createHarness(
        hikes: List<Hike> = emptyList(),
        places: List<MapPlaceSuggestion> = emptyList()
    ): TestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val curatedSource = FakeCuratedTrailSource(
            matchingTrails = listOf(
                CommunityTestFixtures.almbachklammTrail(),
                CommunityTestFixtures.gruensteinTrail()
            )
        )
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = curatedSource,
            commonsPhotoSource = FakeCommonsPhotoSource(),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
            mapCameraTracker = cameraTracker,
            communityOverlayState = CommunityOverlayState(),
            applicationScope = sessionScope.backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val claimCoordinator = MapClaimCoordinator()
        val placeSource = FakeMapPlaceSearchSource(places = places)
        val weatherRepository = FakeWeatherRepository()
        val viewModel = HomeSearchViewModel(
            hikeRepository = FakeHikeRepository(initialHikes = hikes),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = claimCoordinator,
            communitySessionStore = sessionStore,
            mapPlaceSearchSource = placeSource,
            mapCameraTracker = cameraTracker,
            weatherRepository = weatherRepository
        )
        return TestHarness(
            viewModel = viewModel,
            curatedSource = curatedSource,
            placeSource = placeSource,
            claimCoordinator = claimCoordinator,
            cameraTracker = cameraTracker,
            weatherRepository = weatherRepository,
            sessionScope = sessionScope
        )
    }

    private fun sampleHike(id: String, title: String, importedFromListingId: String? = null): Hike = Hike(
        id = HikeId(id),
        title = title,
        dateEpochMillis = 1_767_225_600_000L,
        distanceMeters = 5_000.0,
        route = listOf(
            RouteCoordinate(47.720, 12.820),
            RouteCoordinate(47.725, 12.826)
        ),
        importedFromListingId = importedFromListingId
    )

    private class TestHarness(
        val viewModel: HomeSearchViewModel,
        val curatedSource: FakeCuratedTrailSource,
        val placeSource: FakeMapPlaceSearchSource,
        val claimCoordinator: MapClaimCoordinator,
        val cameraTracker: MapCameraTracker,
        val weatherRepository: FakeWeatherRepository,
        val sessionScope: TestScope
    ) {
        fun advanceAll(millis: Long) {
            sessionScope.advanceTimeBy(millis)
            sessionScope.runCurrent()
        }
    }
}
