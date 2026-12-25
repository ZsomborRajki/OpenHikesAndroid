package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.map.MapRouteOverlay
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeMapRoute
import app.openhikes.core.model.LibraryLine
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.WalkTimeLeftMark
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.RouteEditRoute
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The map reads the full route of the selected hike alone, and draws that hike as the selected one
 * the whole time: with its thinned library line until the route has been read, then with the route.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapShellSelectedRouteTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val lake = HikeId("lake")
    private val ridge = HikeId("ridge")
    private val gorge = HikeId("gorge")
    private val library = SlowLibrary(
        FakeHikeRepository(listOf(hike(lake, 47.70), hike(ridge, 47.80), hike(gorge, 47.90)))
    )
    private val claims = MapClaimCoordinator()
    private val walkController = FakeTrailWalkController()

    /** Every state the map was given, the one from before anything was read left out. */
    private val drawn = mutableListOf<MapOverlayState>()
    private var beforeAnythingWasRead: MapOverlayState? = null
    private lateinit var mapOnScreen: Job

    @Test
    fun aLaunchWithNoHikeSelectedReadsNoRoute() = runTest {
        startShell()

        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(lake, ridge, gorge)
        assertThat(library.routesRead).isEmpty()
    }

    @Test
    fun selectingAHikeReadsItsRouteAloneAndWritingToAnotherReadsNothing() = runTest {
        startShell()

        select(lake)
        assertThat(drawn.last().routes.map { it.hikeId }).containsExactly(lake)
        library.stored.renameHike(ridge, "Renamed")
        library.stored.deleteHike(gorge)
        advanceUntilIdle()

        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(ridge)
        assertThat(library.routesRead).containsExactly(lake)
    }

    @Test
    fun aHikeIsSelectedOnTheMapAtOnceWithItsThinnedLineAndThenWithItsRoute() = runTest {
        startShell()
        val slow = library.holdRoute(lake)

        select(lake)
        val standIn = drawn.last().routes.single()
        assertThat(standIn.hikeId).isEqualTo(lake)
        assertThat(standIn.pointCount).isLessThan(POINTS)
        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(ridge, gorge)

        slow.complete(Unit)
        advanceUntilIdle()
        val route = drawn.last().routes.single()
        assertThat(route.pointCount).isEqualTo(POINTS)
        // Nothing but the shape and the way across the pause is new.
        assertThat(
            route.copy(
                walkedSegments = standIn.walkedSegments,
                pausedSegments = standIn.pausedSegments,
                isStandIn = true
            )
        ).isEqualTo(standIn)
        assertThat(standIn.isSelected).isTrue()
        assertThat(standIn.linePattern).isEqualTo(RouteLinePattern.DASHED)
        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(ridge, gorge)
        assertEachIsAlwaysDrawnOnce()
    }

    @Test
    fun theThinnedLineOfTheHikeBeingOpenedIsNotAnotherHikeToOpen() = runTest {
        val shell = startShell()
        library.holdRoute(lake)
        select(lake)
        shell.onCameraChanged(MapCameraState(center = GeoCoordinate(47.70, 12.80), zoom = 14.0))

        shell.onMapTap(GeoCoordinate(47.7005, 12.80))

        assertThat(shell.openHikeFromMapRequest.value).isNull()
    }

    @Test
    fun aRouteReadForAnEarlierSelectionNeverLandsOnALaterOne() = runTest {
        startShell()
        val slowLake = library.holdRoute(lake)
        val slowRidge = library.holdRoute(ridge)

        select(lake)
        select(ridge)
        val statesBefore = drawn.size
        slowLake.complete(Unit)
        advanceUntilIdle()
        assertThat(drawn.last().routes.single().hikeId).isEqualTo(ridge)
        assertThat(drawn.last().routes.single().pointCount).isLessThan(POINTS)

        slowRidge.complete(Unit)
        advanceUntilIdle()
        assertThat(drawn.last().routes.single().pointCount).isEqualTo(POINTS)
        assertThat(drawn.drop(statesBefore).flatMap { it.routes }.map { it.hikeId }.toSet()).containsExactly(ridge)

        // Switching while a full route is drawn, to a hike that was open before.
        library.holdRoute(lake)
        select(lake)
        assertThat(drawn.last().routes.single().hikeId).isEqualTo(lake)
        assertThat(drawn.last().routes.single().pointCount).isLessThan(POINTS)
        assertEachIsAlwaysDrawnOnce()
    }

    @Test
    fun aHikeNoLongerSelectedIsAThinnedLineAgainAtOnce() = runTest {
        startShell()
        select(lake)

        claims.releaseClaim(HikeDetailRoute(lake))
        advanceUntilIdle()

        assertThat(drawn.last().routes).isEmpty()
        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(lake, ridge, gorge)
        assertEachIsAlwaysDrawnOnce()
    }

    @Test
    fun aDeletedHikeLeavesTheMapOnceAndDoesNotComeBack() = runTest {
        startShell()
        select(lake)
        val slowLines = library.holdLines()

        // Its route is known to be gone first, then its page closes, then the lines are read again.
        library.stored.deleteHike(lake)
        advanceUntilIdle()
        claims.releaseClaim(HikeDetailRoute(lake))
        advanceUntilIdle()
        assertEachIsAlwaysDrawnOnce()
        slowLines.value = false
        advanceUntilIdle()

        assertThat(drawn.map { it.timesDrawn(lake) }).isInOrder(reverseOrder<Int>())
        assertThat(drawn.last().routes).isEmpty()
        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(ridge, gorge)
    }

    @Test
    fun aHikeDeletedWhileItsPageIsOpenIsGoneOnceTheLinesAreReadAgain() = runTest {
        startShell()
        select(lake)

        library.stored.deleteHike(lake)
        advanceUntilIdle()

        assertThat(drawn.last().timesDrawn(lake)).isEqualTo(0)
        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(ridge, gorge)
    }

    @Test
    fun aHikeBeingEditedIsHiddenAndComesBackWithItsNewRouteWithoutBeingReadAnew() = runTest {
        startShell()
        select(lake)
        val edit = RouteEditRoute(lake)

        claims.registerClaim(MapClaim(edit, depth = 2, selectedHikeId = lake, hiddenRouteHikeId = lake))
        advanceUntilIdle()
        assertThat(drawn.last().timesDrawn(lake)).isEqualTo(0)

        val edited = hike(lake, 48.10)
        library.stored.restoreHikeForTest(edited)
        advanceUntilIdle()
        assertThat(drawn.last().timesDrawn(lake)).isEqualTo(0)

        val statesWhileEditing = drawn.size
        claims.releaseClaim(edit)
        advanceUntilIdle()
        val statesAfterwards = drawn.drop(statesWhileEditing)
        assertThat(statesAfterwards).isNotEmpty()
        statesAfterwards.forEach { state ->
            assertThat(state.routes.single().walkedSegments.first().first()).isEqualTo(edited.route.first().coordinate)
        }
        assertThat(library.routesRead).containsExactly(lake)
    }

    @Test
    fun aStartThatRestoresASelectionDrawsTheFullRouteWithTheFirstLines() = runTest {
        val slowLines = library.holdLines()
        claims.registerClaim(MapClaim(HikeDetailRoute(ridge), depth = 1, selectedHikeId = ridge))
        startShell()
        assertThat(drawn).isEmpty()

        slowLines.value = false
        advanceUntilIdle()

        assertThat(drawn.first().routes.single().hikeId).isEqualTo(ridge)
        assertThat(drawn.first().routes.single().pointCount).isEqualTo(POINTS)
        assertEachIsAlwaysDrawnOnce()
        assertThat(library.routesRead).containsExactly(ridge)
    }

    @Test
    fun aStartThatRestoresASelectionDrawsTheLinesBeforeTheRouteHasBeenRead() = runTest {
        val slow = library.holdRoute(ridge)
        claims.registerClaim(MapClaim(HikeDetailRoute(ridge), depth = 1, selectedHikeId = ridge))

        startShell()

        assertThat(drawn.last().libraryLines.map { it.hikeId }).containsExactly(lake, gorge)
        assertThat(drawn.last().routes.single().hikeId).isEqualTo(ridge)
        assertThat(drawn.last().routes.single().isStandIn).isTrue()

        slow.complete(Unit)
        advanceUntilIdle()
        assertThat(drawn.last().routes.single().pointCount).isEqualTo(POINTS)
        assertEachIsAlwaysDrawnOnce()
    }

    @Test
    fun aMapBackFromTheBackgroundKeepsTheFullRouteAndItsShadingWhileTheyAreReadAgain() = runTest {
        library.stored.restoreHikeForTest(hike(lake, 47.70, metersUpPerPoint = 3.0))
        val shell = startShell()
        select(lake)
        val before = drawn.last()
        assertThat(before.routes.single().pointCount).isEqualTo(POINTS)
        assertThat(before.routes.single().shadedStretches).isNotEmpty()

        // Long enough away that the map stops reading, and back while the library is slow.
        mapOnScreen.cancel()
        advanceUntilIdle()
        val slow = library.holdRoute(lake)
        drawn.clear()
        putOnScreen(shell)
        assertThat(library.routesRead).containsExactly(lake, lake)
        assertThat(drawn.toSet()).containsExactly(before)

        slow.complete(Unit)
        advanceUntilIdle()
        assertThat(drawn.last()).isEqualTo(before)
        drawn.forEach { assertThat(it.routes.single().pointCount).isEqualTo(POINTS) }
    }

    @Test
    fun theTimeLeftWaitsForTheFullRouteItStandsOn() = runTest {
        // So short that its thinned line is the route itself.
        val short = hike(HikeId("short"), 48.0, points = 3)
        library.stored.restoreHikeForTest(short)
        val shell = startShell()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { shell.mapWalkTimeLeft.collect {} }
        listOf(lake, short.id).forEach { walked ->
            walkController.setProgress(
                TrailWalkProgressState(
                    hikeId = walked,
                    timeLeftMark = WalkTimeLeftMark(walked, GeoCoordinate(47.72, 12.80), 60.0 * 60)
                )
            )
            val slow = library.holdRoute(walked)

            select(walked)
            assertThat(drawn.last().routes.single().hikeId).isEqualTo(walked)
            assertThat(shell.mapWalkTimeLeft.value).isNull()

            slow.complete(Unit)
            advanceUntilIdle()
            assertThat(shell.mapWalkTimeLeft.value?.hikeId).isEqualTo(walked)
        }
    }

    @Test
    fun aPauseIsAGapInTheThinnedLineAndInTheRouteOfTheSelectedHike() = runTest {
        startShell()
        val slow = library.holdRoute(lake)

        select(lake)
        val standIn = drawn.last().routes.single()
        assertThat(standIn.walkedSegments).hasSize(2)

        slow.complete(Unit)
        advanceUntilIdle()
        val route = drawn.last().routes.single()
        assertThat(route.walkedSegments.map { it.size }).containsExactly(PAUSE_AT, POINTS - PAUSE_AT).inOrder()
        assertThat(route.pausedSegments).hasSize(1)
    }

    @Test
    fun aNewPlaceStartsAtTheMiddlePointOfTheSelectedHikesFullRoute() = runTest {
        val shell = startShell()
        val route = hike(lake, 47.70).route
        val middle = route[route.size / 2].coordinate
        assertThat(LibraryLineOutline.runs(route).flatten()).doesNotContain(middle)

        select(lake)

        assertThat(shell.defaultAddPlaceCoordinate(lake)).isEqualTo(middle)
        // Of a hike the library does not hold, the map's own center.
        assertThat(shell.defaultAddPlaceCoordinate(HikeId("gone"))).isEqualTo(shell.latestCameraState.value.center)
    }

    @Test
    fun aNewPlaceStartsOnTheThinnedLineUntilTheFullRouteHasBeenRead() = runTest {
        val shell = startShell()
        library.holdRoute(lake)

        select(lake)

        val thinned = LibraryLineOutline.runs(hike(lake, 47.70).route).flatten()
        assertThat(shell.defaultAddPlaceCoordinate(lake)).isEqualTo(thinned[thinned.size / 2])
    }

    private fun assertEachIsAlwaysDrawnOnce() {
        assertThat(drawn).isNotEmpty()
        drawn.forEachIndexed { index, state ->
            listOf(lake, ridge, gorge).forEach { hikeId ->
                assertWithMessage("$hikeId in state $index of ${drawn.size}")
                    .that(state.timesDrawn(hikeId)).isEqualTo(1)
            }
        }
    }

    private fun MapOverlayState.timesDrawn(hikeId: HikeId): Int =
        routes.count { it.hikeId == hikeId } + libraryLines.count { it.hikeId == hikeId }

    private val MapRouteOverlay.pointCount: Int
        get() = walkedSegments.sumOf { it.size }

    /** Opens [hikeId]'s page over the map, in place of the one that is open. */
    private fun TestScope.select(hikeId: HikeId) {
        val page = HikeDetailRoute(hikeId)
        claims.registerClaim(MapClaim(page, depth = 1, selectedHikeId = hikeId))
        claims.syncBackStack(listOf(MapHomeRoute, page))
        advanceUntilIdle()
    }

    private fun TestScope.startShell(): MapShellViewModel {
        val shell = createShellViewModel()
        beforeAnythingWasRead = shell.chromeUiState.value.overlayState
        putOnScreen(shell)
        return shell
    }

    /** Shows the map, and keeps what it draws in [drawn], until [mapOnScreen] is cancelled. */
    private fun TestScope.putOnScreen(shell: MapShellViewModel) {
        mapOnScreen = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shell.chromeUiState.collect { chrome ->
                if (chrome.overlayState !== beforeAnythingWasRead) drawn += chrome.overlayState
            }
        }
        advanceUntilIdle()
    }

    private fun createShellViewModel() = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = library,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = claims,
        recordingController = FakeRecordingController(),
        trailWalkController = walkController,
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt()
    )

    /** A straight way north with a pause in it, whose middle point its thinned line leaves out. */
    private fun hike(id: HikeId, latitude: Double, points: Int = POINTS, metersUpPerPoint: Double? = null) = Hike(
        id = id,
        title = id.value,
        distanceMeters = 2_000.0,
        dateEpochMillis = 10_000L,
        tintHex = "#D85A17",
        routeBorderHex = RouteBorder.WHITE_HEX,
        routeWidthDp = 5.5,
        linePattern = RouteLinePattern.DASHED,
        route = List(points) { index ->
            RouteCoordinate(
                latitude = latitude + index * 0.0001,
                longitude = 12.80,
                elevationMeters = metersUpPerPoint?.let { it * index },
                boundary = RouteBoundary.PAUSED.takeIf { index == PAUSE_AT }
            )
        }
    )

    /** A library that answers when the test lets it, as one on a busy phone does. */
    private class SlowLibrary(val stored: FakeHikeRepository) : HikeRepository by stored {
        /** Whose route the map asked for, in order. */
        val routesRead = mutableListOf<HikeId>()
        private val heldRoutes = mutableMapOf<HikeId, CompletableDeferred<Unit>>()
        private val holdsLines = MutableStateFlow(false)

        /** Keeps [hikeId]'s route back until the answer is completed. */
        fun holdRoute(hikeId: HikeId) = CompletableDeferred<Unit>().also { heldRoutes[hikeId] = it }

        /** Leaves the thinned lines as they are until the answer is `false` again. */
        fun holdLines(): MutableStateFlow<Boolean> = holdsLines.apply { value = true }

        override val libraryLines: Flow<List<LibraryLine>> = holdsLines.flatMapLatest { held ->
            if (held) emptyFlow() else stored.libraryLines
        }

        /** The hike's page and its shading read the same route, so they wait for it too. */
        override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow {
            heldRoutes[hikeId]?.await()
            emitAll(stored.observeHike(hikeId))
        }

        override fun observeMapRoute(hikeId: HikeId): Flow<HikeMapRoute?> = flow {
            routesRead += hikeId
            heldRoutes[hikeId]?.await()
            emitAll(stored.observeMapRoute(hikeId))
        }
    }

    private companion object {
        const val POINTS = 600
        const val PAUSE_AT = 250
    }
}
