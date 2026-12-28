package app.openhikes.feature.community

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapVisibleRegion
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CuratedTrailBoundingBox
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailQuery
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.haptics.InteractionHaptic
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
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
    fun earlyHeadingWaitsForItsRowsAndMissingNameClearsTheOldHeading() = runTest {
        val source = FakeCuratedTrailSource(CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.gruensteinTrail())))
        val first = GeoCoordinate(47.674, 13.019)
        val second = GeoCoordinate(47.900, 13.400)
        val names = object : StopPlaceSearchSource by stubStopPlaceSearchSource(null) {
            override suspend fun reverseName(coordinate: GeoCoordinate): String? = when (coordinate) {
                first -> "A"
                second -> "B"
                else -> null
            }
        }
        val store = createSessionStore(
            ApplicationProvider.getApplicationContext(),
            source,
            FakeCommonsPhotoSource(),
            MapCameraTracker(),
            TestScope(mainDispatcherRule.testDispatcher),
            names = names
        )
        store.searchAround(first)
        runCurrent()
        source.trailsOutcome = CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE)
        store.searchAround(second)
        runCurrent()
        assertThat(store.snapshot.value.areaName).isEqualTo("A")
        assertThat(store.snapshot.value.searchedArea?.center).isEqualTo(first)
        assertThat(store.snapshot.value.listings).hasSize(1)

        var release = CompletableDeferred<Unit>()
        source.trailsProvider = { _, _ ->
            release.await()
            CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.almbachklammTrail()))
        }
        store.searchAround(second)
        runCurrent()
        assertThat(store.snapshot.value.areaName).isEqualTo("A")
        release.complete(Unit)
        runCurrent()
        assertThat(store.snapshot.value.areaName).isEqualTo("B")
        assertThat(store.snapshot.value.searchedArea?.center).isEqualTo(second)
        release = CompletableDeferred()
        store.searchAround(GeoCoordinate(48.0, 14.0))
        runCurrent()
        assertThat(store.snapshot.value.areaName).isEqualTo("B")
        release.complete(Unit)
        runCurrent()
        assertThat(store.snapshot.value.areaName).isNull()
    }

    @Test
    fun rowsDoNotWaitForNamesAndSupersededNamesCannotReplaceThem() = runTest {
        val late = CompletableDeferred<String>()
        val stale = CompletableDeferred<String>()
        var answer = late
        val names = object : StopPlaceSearchSource by stubStopPlaceSearchSource(null) {
            override suspend fun reverseName(coordinate: GeoCoordinate): String = answer.await()
        }
        val store = createSessionStore(
            ApplicationProvider.getApplicationContext(),
            FakeCuratedTrailSource(CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.gruensteinTrail()))),
            FakeCommonsPhotoSource(),
            MapCameraTracker(),
            TestScope(mainDispatcherRule.testDispatcher),
            names = names
        )
        store.searchAround(GeoCoordinate(47.674, 13.019))
        runCurrent()
        assertThat(store.snapshot.value.listings).hasSize(1)
        assertThat(store.snapshot.value.areaName).isNull()
        late.complete("A")
        runCurrent()
        assertThat(store.snapshot.value.areaName).isEqualTo("A")
        answer = stale
        store.searchAround(GeoCoordinate(47.900, 13.400))
        runCurrent()
        assertThat(store.snapshot.value.areaName).isNull()
        answer = CompletableDeferred("C")
        store.searchAround(GeoCoordinate(48.0, 14.0))
        runCurrent()
        stale.complete("B")
        runCurrent()
        assertThat(store.snapshot.value.areaName).isEqualTo("C")
    }

    @Test
    fun reopeningRetriesAFailedFirstSearchAndReusesASuccessfulEmptyAnswer() = runTest {
        val source = FakeCuratedTrailSource(CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE))
        val camera = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val store = createSessionStore(
            ApplicationProvider.getApplicationContext(),
            source,
            FakeCommonsPhotoSource(),
            camera,
            TestScope(mainDispatcherRule.testDispatcher)
        )
        store.startBrowsing()
        runCurrent()
        assertThat(store.snapshot.value.phase).isEqualTo(CommunityBrowsePhase.FAILED)
        assertThat(store.snapshot.value.searchedArea).isNull()
        source.trailsOutcome = CuratedTrailOutcome.Trails(emptyList())
        repeat(2) {
            store.stopBrowsing()
            store.startBrowsing()
            runCurrent()
            assertThat(store.snapshot.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        }
        assertThat(source.requestedAreas).hasSize(2)
        store.stopBrowsing()
    }

    @Test
    fun loadsListingsPublishesMapOverlayFindsTitlesAndClearsOnStop() = runTest {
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
            stagingManager = CommunityStagingManager(context, mainDispatcherRule.testDispatcher),
            mapCameraTracker = cameraTracker,
            communityOverlayState = overlayState,
            applicationScope = sessionScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val viewModel = CommunityBrowseViewModel(
            sessionStore = sessionStore,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapCameraTracker = cameraTracker,
            defaultDispatcher = mainDispatcherRule.testDispatcher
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

        sessionStore.scheduleTitleSearch("Almbach")
        sessionScope.advanceTimeBy(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 1L)
        sessionScope.runCurrent()
        advanceUntilIdle()
        assertThat(sessionStore.matchingListings.value.map { it.title }).containsExactly("Almbachklamm Trail")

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
            stagingManager = CommunityStagingManager(context, mainDispatcherRule.testDispatcher),
            mapCameraTracker = cameraTracker,
            communityOverlayState = overlayState,
            applicationScope = sessionScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val viewModel = CommunityBrowseViewModel(
            sessionStore = sessionStore,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapCameraTracker = cameraTracker,
            defaultDispatcher = mainDispatcherRule.testDispatcher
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
    fun trailsNearbyUsesTheProjectedSpanButOnlyViewportSearchUsesTheProjectedBounds() = runTest {
        val viewport = MapVisibleRegion(
            center = GeoCoordinate(48.0, 11.5),
            bounds = GeoBoundingBox(47.875, 11.0, 48.375, 12.0),
            latitudeDelta = 0.5,
            longitudeDelta = 1.0
        )
        val camera = MapCameraTracker().apply { updateVisibleRegion(viewport) }
        val source = FakeCuratedTrailSource(CuratedTrailOutcome.Trails(emptyList()))
        val store = createSessionStore(
            ApplicationProvider.getApplicationContext(),
            source,
            FakeCommonsPhotoSource(),
            camera,
            TestScope(mainDispatcherRule.testDispatcher)
        )

        store.searchAround(GeoCoordinate(45.0, 13.0))
        runCurrent()
        store.searchAround(GeoCoordinate(45.0, 179.75))
        runCurrent()
        store.searchCurrentRegion()
        runCurrent()

        val (place, dateLine, visible) = source.requestedAreas
        assertThat(CuratedTrailQuery.searchBoxes(place))
            .containsExactly(CuratedTrailBoundingBox(44.75, 12.5, 45.25, 13.5))
        assertThat(CuratedTrailQuery.searchBoxes(dateLine)).containsExactly(
            CuratedTrailBoundingBox(44.75, 179.25, 45.25, 180.0),
            CuratedTrailBoundingBox(44.75, -180.0, 45.25, -179.75)
        )
        assertThat(CuratedTrailQuery.searchBoxes(visible))
            .containsExactly(CuratedTrailBoundingBox(47.875, 11.0, 48.375, 12.0))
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
    fun aReplacedSearchsPhotosGoEvenIfTheHikerLeavesAsTheNewOnesAppear() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folders = mutableListOf<File>()
        val commonsSource = object : app.openhikes.core.model.CommonsPhotoSource by FakeCommonsPhotoSource() {
            override suspend fun photosInArea(
                area: app.openhikes.core.model.CommunitySearchArea,
                stagingDirectoryPath: String
            ): List<app.openhikes.core.model.CommonsTrailPhoto> {
                folders += File(stagingDirectoryPath)
                return CommunityTestFixtures.sampleCommonsPhotos()
            }
        }
        // Deleting waits here until the test lets it run.
        val diskWork = ArrayDeque<Runnable>()
        val disk = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = diskWork.addLast(block)
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val store = createSessionStore(
            context,
            FakeCuratedTrailSource(CuratedTrailOutcome.Trails(emptyList())),
            commonsSource,
            MapCameraTracker(),
            sessionScope,
            stagingDispatcher = disk
        )
        store.searchAround(GeoCoordinate(47.674, 13.019))
        sessionScope.runCurrent()
        store.searchAround(GeoCoordinate(47.900, 13.400))
        sessionScope.runCurrent()
        val (replaced, shown) = folders
        assertThat(replaced.exists()).isTrue()
        assertThat(diskWork).hasSize(1)

        store.stopBrowsing()
        diskWork.removeFirst().run()
        sessionScope.runCurrent()

        assertThat(replaced.exists()).isFalse()
        assertThat(shown.exists()).isTrue()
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

        val second = viewModel.rowLines.value
        assertThat(second.keys).containsExactly(almbach.listingId, refused.listingId).inOrder()
        assertThat(second.getValue(almbach.listingId)).isSameInstanceAs(first.getValue(almbach.listingId))
        assertThat(second.getValue(refused.listingId))
            .isEqualTo(HikeLineSketch.fitRoute(CommunityTestFixtures.gruensteinTrail().route))
        collector.cancel()
    }

    @Test
    fun aMovedRowLeadsTheListAloneAndAnOverlappingRefreshKeepsTheShortlistAhead() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trails = listOf("A", "B", "C", "D").mapIndexed { index, title ->
            CommunityTestFixtures.almbachklammTrail().copy(relationId = 9_100L + index, title = "$title Trail")
        }
        val (a, b, c) = trails
        val d = trails[3]
        val curatedSource = FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(listOf(a, b, c)))
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val overlayState = CommunityOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = createSessionStore(
            context,
            curatedSource,
            FakeCommonsPhotoSource(),
            cameraTracker,
            sessionScope,
            overlayState
        )
        val viewModel = createViewModel(sessionStore, cameraTracker)
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()
        val overlayBefore = overlayState.overlay.value
        val (aId, bId, cId) = listOf(a, b, c).map { it.toListing().id }

        viewModel.moveHaptics.test {
            viewModel.onEnterReorderMode()
            repeat(2) {
                viewModel.onMoveListing(cId, -1)
                sessionScope.advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(InteractionHaptic.MOVED)
            }
            // A move past the top is no move at all.
            viewModel.onMoveListing(cId, -1)
            sessionScope.advanceUntilIdle()
            expectNoEvents()
        }

        val moved = viewModel.uiState.value
        assertThat(moved.isReordering).isTrue()
        assertThat(moved.listings.map { it.id }).containsExactly(cId, aId, bId).inOrder()
        // The map keeps the search's answer: the same routes and pins, nothing republished.
        assertThat(overlayState.overlay.value).isSameInstanceAs(overlayBefore)
        assertThat(sessionStore.snapshot.value.listings.map { it.id }).containsExactly(aId, bId, cId).inOrder()

        // The next answer drops A and finds D, which it ranks first.
        curatedSource.trailsOutcome = CuratedTrailOutcome.Trails(listOf(d, b, c))
        sessionStore.searchCurrentRegion()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        val refreshed = viewModel.uiState.value
        assertThat(refreshed.listings.map { it.id }).containsExactly(cId, bId, d.toListing().id).inOrder()
        assertThat(overlayState.overlay.value?.pins?.map { it.listingId })
            .containsExactly(d.toListing().id, bId, cId).inOrder()

        // Leaving the tab puts the controls away and keeps the order for this session.
        sessionStore.stopBrowsing()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.isReordering).isFalse()
        assertThat(viewModel.uiState.value.listings.map { it.id }).containsExactly(cId, bId, d.toListing().id).inOrder()
        collector.cancel()
    }

    @Test
    fun twoQuickMovesApplyAtOnceInTheOrderTheyWereTapped() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trails = listOf("A", "B", "C").mapIndexed { index, title ->
            CommunityTestFixtures.almbachklammTrail().copy(relationId = 9_200L + index, title = "$title Trail")
        }
        val (aId, bId, cId) = trails.map { it.toListing().id }
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = createSessionStore(
            context,
            FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(trails)),
            FakeCommonsPhotoSource(),
            cameraTracker,
            sessionScope
        )
        sessionStore.startBrowsing()
        sessionScope.advanceUntilIdle()

        // Nothing runs between the taps: each move reads the order the one before it left.
        sessionStore.moveListing(aId, 1)
        sessionStore.moveListing(cId, -1)

        assertThat(sessionStore.handOrder.value.arranged(sessionStore.snapshot.value.listings).map { it.id })
            .containsExactly(bId, cId, aId).inOrder()
    }

    @Test
    fun anOrderLivesInItsSessionStoreAloneSoTheNextLaunchStartsFromTheSearchOrder() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trails = listOf(CommunityTestFixtures.almbachklammTrail(), CommunityTestFixtures.gruensteinTrail())
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val firstLaunch = createSessionStore(
            context,
            FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(trails)),
            FakeCommonsPhotoSource(),
            cameraTracker,
            sessionScope
        )
        firstLaunch.startBrowsing()
        sessionScope.advanceUntilIdle()
        firstLaunch.moveListing(trails[1].toListing().id, -1)
        sessionScope.advanceUntilIdle()
        assertThat(firstLaunch.handOrder.value.isEmpty).isFalse()

        val nextLaunch = createSessionStore(
            context,
            FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(trails)),
            FakeCommonsPhotoSource(),
            cameraTracker,
            sessionScope
        )
        val viewModel = createViewModel(nextLaunch, cameraTracker)
        val collector = backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.onStartBrowsing()
        advanceUntilIdle()
        sessionScope.advanceUntilIdle()

        assertThat(viewModel.uiState.value.listings.map { it.title })
            .containsExactly("Almbachklamm Trail", "Grünstein Ridge").inOrder()
        collector.cancel()
    }

    @Test
    fun aListingFoundBothNearbyAndByNameIsDrawnFromTheCopyThatCarriesARoute() {
        val withRoute = CommunityTestFixtures.almbachklammTrail().toListing()
        val nameOnly = withRoute.copy(route = emptyList())

        val routes = CommunitySessionStore.routesByListing(listOf(nameOnly, withRoute))

        assertThat(routes).containsExactly(withRoute.id, withRoute.route)
    }

    /**
     * The store works in [sessionScope] itself, never its `backgroundScope`: advancing until idle
     * leaves background work queued, so a test reading the store after it would read whatever its
     * searches, photos and lines had reached by then, not where they settle.
     */
    private fun createSessionStore(
        context: Context,
        curatedSource: FakeCuratedTrailSource,
        commonsSource: app.openhikes.core.model.CommonsPhotoSource,
        cameraTracker: MapCameraTracker,
        sessionScope: TestScope,
        overlayState: CommunityOverlayState = CommunityOverlayState(),
        names: StopPlaceSearchSource = stubStopPlaceSearchSource("Berchtesgaden"),
        stagingDispatcher: CoroutineDispatcher = mainDispatcherRule.testDispatcher
    ): CommunitySessionStore = CommunitySessionStore(
        context = context,
        curatedTrailSource = curatedSource,
        commonsPhotoSource = commonsSource,
        stopPlaceSearchSource = names,
        stagingManager = CommunityStagingManager(context, stagingDispatcher),
        mapCameraTracker = cameraTracker,
        communityOverlayState = overlayState,
        applicationScope = sessionScope,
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
        mapCameraTracker = cameraTracker,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun stubStopPlaceSearchSource(areaName: String?): StopPlaceSearchSource = object : StopPlaceSearchSource {
        override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer =
            TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = areaName

        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = areaName
    }
}
