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
import app.openhikes.core.model.HikeLineSketch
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
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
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
        sessionScope.advanceTimeBy(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 1L)
        sessionScope.runCurrent()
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

    @Test
    fun retryAfterFailedRefreshRetriesAttemptedAreaInsteadOfPreviousLoadedArea() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val areaACenter = GeoCoordinate(47.674, 13.019)
        val areaBCenter = GeoCoordinate(47.900, 13.400)
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.almbachklammTrail()))
        )
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = areaACenter, zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore =
            createSessionStore(context, curatedSource, FakeCommonsPhotoSource(), cameraTracker, sessionScope)
        val viewModel = createViewModel(sessionStore, cameraTracker)
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }

        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        cameraTracker.update(MapCameraState(center = areaBCenter, zoom = 12.5))
        curatedSource.trailsOutcome = CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
        sessionStore.searchCurrentRegion()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()
        assertThat(viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.FAILED)

        curatedSource.trailsOutcome = CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.gruensteinTrail()))
        viewModel.onRetry()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        assertThat(curatedSource.requestedAreas.map { it.center })
            .containsExactly(areaACenter, areaBCenter, areaBCenter)
            .inOrder()
        assertThat(viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        collector.cancel()
    }

    @Test
    fun trailsAroundAPlaceReplaceTrailsListedElsewhere() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val areaACenter = GeoCoordinate(47.674, 13.019)
        val placeCenter = GeoCoordinate(47.55, 12.98)
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.almbachklammTrail()))
        )
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = areaACenter, zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore =
            createSessionStore(context, curatedSource, FakeCommonsPhotoSource(), cameraTracker, sessionScope)
        val viewModel = createViewModel(sessionStore, cameraTracker)
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()
        sessionStore.stopBrowsing()

        // Trails nearby on a looked-up place, then the Community trails list opening, while the
        // camera has not yet arrived at the place.
        cameraTracker.update(MapCameraState(center = GeoCoordinate(48.1, 11.5), zoom = 12.5))
        sessionStore.searchAround(placeCenter)
        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        assertThat(curatedSource.requestedAreas.map { it.center })
            .containsExactly(areaACenter, placeCenter)
            .inOrder()
        assertThat(sessionStore.snapshot.value.searchedArea?.center).isEqualTo(placeCenter)
        assertThat(viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        collector.cancel()
    }

    @Test
    fun aFirstSearchAroundAPlaceIsNotReplacedByTheCamerasArea() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val placeCenter = GeoCoordinate(47.55, 12.98)
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.almbachklammTrail()))
        )
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(48.1, 11.5), zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore =
            createSessionStore(context, curatedSource, FakeCommonsPhotoSource(), cameraTracker, sessionScope)
        val viewModel = createViewModel(sessionStore, cameraTracker)
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }

        sessionStore.searchAround(placeCenter)
        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        assertThat(curatedSource.requestedAreas.map { it.center }).containsExactly(placeCenter)
        assertThat(viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        collector.cancel()
    }

    @Test
    fun cancellingPhotoRefreshOnStopBrowsingPreservesPreviousAreaPhotoPins() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val areaACenter = GeoCoordinate(47.674, 13.019)
        val areaBCenter = GeoCoordinate(47.900, 13.400)
        val trailA = CommunityTestFixtures.almbachklammTrail()
        val curatedSource = FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(listOf(trailA)))
        val photosA = CommunityTestFixtures.sampleCommonsPhotos()
        val gateB = kotlinx.coroutines.CompletableDeferred<List<app.openhikes.core.model.CommonsTrailPhoto>>()
        val commonsSource = object : app.openhikes.core.model.CommonsPhotoSource {
            var areaCalls = 0
            override suspend fun photosAlongRoute(
                route: List<app.openhikes.core.model.RouteCoordinate>,
                stagingDirectoryPath: String
            ): List<app.openhikes.core.model.CommonsTrailPhoto> = emptyList()

            override suspend fun photosInArea(
                area: app.openhikes.core.model.CommunitySearchArea,
                stagingDirectoryPath: String
            ): List<app.openhikes.core.model.CommonsTrailPhoto> {
                areaCalls += 1
                return if (areaCalls == 1) photosA else gateB.await()
            }
        }
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = areaACenter, zoom = 12.5))
        }
        val overlayState = CommunityOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore =
            createSessionStore(context, curatedSource, commonsSource, cameraTracker, sessionScope, overlayState)
        val viewModel = createViewModel(sessionStore, cameraTracker)
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }

        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()
        assertThat(overlayState.overlay.value?.areaPhotoGroups).hasSize(2)

        curatedSource.trailsOutcome = CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
        cameraTracker.update(MapCameraState(center = areaBCenter, zoom = 12.5))
        sessionStore.searchCurrentRegion()
        sessionScope.runCurrent()
        sessionStore.stopBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()
        assertThat(viewModel.uiState.value.listings.map { it.title }).containsExactly(trailA.title)
        assertThat(sessionStore.snapshot.value.areaPhotos).hasSize(photosA.size)
        assertThat(overlayState.overlay.value?.areaPhotoGroups).hasSize(2)
        collector.cancel()
    }

    @Test
    fun eachListedTrailsRowGetsItsOwnLineAndKeepsItWhileANewAnswerStillListsIt() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val almbach = CommunityTestFixtures.almbachklammTrail()
        // Its relation answered without a route: its row keeps the route symbol.
        val refused = CommunityTestFixtures.gruensteinTrail().copy(route = emptyList())
        val curatedSource = FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(listOf(almbach, refused)))
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore =
            createSessionStore(context, curatedSource, FakeCommonsPhotoSource(), cameraTracker, sessionScope)
        val viewModel = createViewModel(sessionStore, cameraTracker)
        val collector = backgroundScope.launch {
            launch { viewModel.uiState.collect {} }
            viewModel.rowLines.collect {}
        }

        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()
        // The store works in the session's background scope, which advancing until idle leaves be.
        sessionScope.runCurrent()

        val first = viewModel.rowLines.value
        assertThat(first.keys).containsExactly(almbach.listingId)
        assertThat(first.getValue(almbach.listingId)).isEqualTo(HikeLineSketch.fitRoute(almbach.route))

        // A new answer that still lists the gorge, now with the ridge's route.
        curatedSource.trailsOutcome = CuratedTrailOutcome.Trails(
            listOf(CommunityTestFixtures.almbachklammTrail(), CommunityTestFixtures.gruensteinTrail())
        )
        viewModel.onRetry()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()
        // The store works in the session's background scope, which advancing until idle leaves be.
        sessionScope.runCurrent()

        val second = viewModel.rowLines.value
        assertThat(second.keys).containsExactly(almbach.listingId, refused.listingId).inOrder()
        assertThat(second.getValue(almbach.listingId)).isSameInstanceAs(first.getValue(almbach.listingId))
        assertThat(second.getValue(refused.listingId))
            .isEqualTo(HikeLineSketch.fitRoute(CommunityTestFixtures.gruensteinTrail().route))
        collector.cancel()
    }

    @Test
    fun aListingFoundBothNearbyAndByNameIsDrawnFromTheCopyThatCarriesARoute() {
        val withRoute = CommunityTestFixtures.almbachklammTrail().toListing()
        val nameOnly = withRoute.copy(route = emptyList())

        val routes = CommunitySessionStore.routesByListing(listOf(nameOnly, withRoute))

        assertThat(routes).containsExactly(withRoute.id, withRoute.route)
    }

    private fun createSessionStore(
        context: Context,
        curatedSource: FakeCuratedTrailSource,
        commonsSource: app.openhikes.core.model.CommonsPhotoSource,
        cameraTracker: MapCameraTracker,
        sessionScope: TestScope,
        overlayState: CommunityOverlayState = CommunityOverlayState()
    ): CommunitySessionStore = CommunitySessionStore(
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

    private fun createViewModel(
        sessionStore: CommunitySessionStore,
        cameraTracker: MapCameraTracker
    ): CommunityBrowseViewModel = CommunityBrowseViewModel(
        sessionStore = sessionStore,
        hikeRepository = FakeHikeRepository(),
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        mapCameraTracker = cameraTracker
    )

    private fun stubStopPlaceSearchSource(areaName: String?): StopPlaceSearchSource = object : StopPlaceSearchSource {
        override suspend fun search(query: String, biasBounds: GeoBoundingBox?): Result<List<TrailStopSearchResult>> =
            Result.success(emptyList())

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = areaName

        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = areaName
    }
}
