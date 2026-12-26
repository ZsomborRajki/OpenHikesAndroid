package app.openhikes.feature.trailmaker

import app.cash.turbine.test
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegPath
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.haptics.InteractionHaptic
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Changing the travel mode between the two Trail Maker offers: every leg asked again in the new
 * mode along its own way, the stops and the loop kept, answers for a mode the hiker has left or a
 * stop since moved dropped, and a drawing kept in Cycling or Driving, which are no longer offered,
 * opening in Walking.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerTravelModeViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val south = TrailWaypoint.at(GeoCoordinate(47.7180, 12.8300), name = "Thumsee", id = "a")
    private val aside = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8350), name = "Hut", id = "b")
    private val north = TrailWaypoint.at(GeoCoordinate(47.7220, 12.8300), name = "Viewpoint", id = "c")
    private val stops = listOf(south, aside, north)

    private val overlayState = TrailDraftOverlayState()
    private val hikeRepository = FakeHikeRepository()

    /** A bend east of the straight line for a hike, west of it for a walk: two ways, one per mode. */
    private fun bend(ends: TrailLegEnds, mode: TrailTravelMode): GeoCoordinate {
        val middle = RouteGeometry.interpolate(ends.start, ends.end, 0.5)
        val shift = if (mode == TrailTravelMode.HIKING) BEND_DEGREES else -BEND_DEGREES
        return GeoCoordinate(middle.latitude, middle.longitude + shift)
    }

    private fun routeAlong(ends: TrailLegEnds, mode: TrailTravelMode): TrailLegRoute {
        val shape = listOf(ends.start, bend(ends, mode), ends.end)
        val other = if (mode == TrailTravelMode.HIKING) TrailTravelMode.WALKING else TrailTravelMode.HIKING
        val otherShape = listOf(ends.start, bend(ends, other), ends.end)
        return TrailLegRoute(
            coordinates = shape,
            distanceMeters = RouteGeometry.lengthMeters(shape),
            snap = TrailLegSnap.Snapped,
            alternatives = listOf(TrailLegPath(otherShape, RouteGeometry.lengthMeters(otherShape)))
        )
    }

    /** The production router's shape: each offered mode its own way, and no answer for any other. */
    private fun modeRouter(): FakeTrailLegRouter = FakeTrailLegRouter(
        handler = { ends, mode -> if (mode.isOffered) routeAlong(ends, mode) else null }
    )

    private fun TestScope.openMaker(
        router: FakeTrailLegRouter,
        draft: FakeTrailDraftRepository = FakeTrailDraftRepository(
            initialDraft = StoredTrailDraft(waypoints = stops, returnsToStart = true)
        )
    ): TrailMakerViewModel {
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = draft,
            hikeRepository = hikeRepository,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    private fun legShapes(): List<List<GeoCoordinate>> =
        requireNotNull(overlayState.overlay.value).legs.map { it.coordinates }

    /** Each leg of the loop through [points] along [mode]'s way. */
    private fun expectedShapes(mode: TrailTravelMode, points: List<TrailWaypoint> = stops): List<List<GeoCoordinate>> =
        (points + points.first()).zipWithNext { from, to ->
            val ends = TrailLegEnds.between(from, to)
            listOf(ends.start, bend(ends, mode), ends.end)
        }

    @Test
    fun walkingAsksEveryLegAgainAndDrawsItsOwnWayAroundTheSameLoop() = runTest(testDispatcher) {
        val router = modeRouter()
        val draft = FakeTrailDraftRepository(initialDraft = StoredTrailDraft(waypoints = stops, returnsToStart = true))
        val viewModel = openMaker(router, draft)
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.HIKING))
        val hikedSeconds = viewModel.uiState.value.travelTimeSeconds
        val askedBefore = router.requestedLegs.size

        viewModel.haptics.test {
            val walk = TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING)
            viewModel.onAction(walk)
            advanceUntilIdle()
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.CHOICE_CHANGED)
            viewModel.onAction(walk)
            advanceUntilIdle()
            expectNoEvents()
        }

        val state = viewModel.uiState.value
        assertThat(state.travelMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(state.canSnapToPaths).isTrue()
        assertThat(state.worstLegSnap).isNull()
        assertThat(router.requestedLegs.drop(askedBefore).map { it.second })
            .containsExactly(TrailTravelMode.WALKING, TrailTravelMode.WALKING, TrailTravelMode.WALKING)
        // Same stops in the same order, the loop still closed, each leg along the walking way.
        val overlay = requireNotNull(overlayState.overlay.value)
        assertThat(overlay.pins.map { it.id }).containsExactly("a", "b", "c").inOrder()
        assertThat(overlay.returnsToStart).isTrue()
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.WALKING))
        assertThat(overlay.legs.all { it.alternatives.size == 1 }).isTrue()
        // Time follows the walking pace over the walked distance.
        assertThat(state.travelTimeSeconds)
            .isWithin(1.0)
            .of(state.distanceMeters / TrailTravelMode.WALKING.paceMetersPerSecond)
        assertThat(state.travelTimeSeconds).isNotEqualTo(hikedSeconds)
        assertThat(draft.currentStoredDraft.travelMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(draft.currentStoredDraft.returnsToStart).isTrue()
    }

    @Test
    fun aDrawingKeptInCyclingOpensInWalkingAlongWalkingsOwnWay() = runTest(testDispatcher) {
        reopensInWalking(kept = TrailTravelMode.CYCLING)
    }

    @Test
    fun aDrawingKeptInDrivingOpensInWalkingAlongWalkingsOwnWay() = runTest(testDispatcher) {
        reopensInWalking(kept = TrailTravelMode.DRIVING)
    }

    /** Opens a loop kept in [kept], a mode Trail Maker no longer offers, and checks it is walked. */
    private fun TestScope.reopensInWalking(kept: TrailTravelMode) {
        val router = modeRouter()
        val draft = FakeTrailDraftRepository(
            initialDraft = StoredTrailDraft(waypoints = stops, returnsToStart = true, travelMode = kept)
        )
        val viewModel = openMaker(router, draft)

        // Shown, routed and timed as Walking, which the selector offers and the hiker can change.
        val state = viewModel.uiState.value
        assertThat(state.travelMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(state.canSnapToPaths).isTrue()
        assertThat(state.worstLegSnap).isNull()
        assertThat(router.requestedLegs.map { it.second }.distinct()).containsExactly(TrailTravelMode.WALKING)
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.WALKING))
        assertThat(state.travelTimeSeconds)
            .isWithin(1.0)
            .of(state.distanceMeters / TrailTravelMode.WALKING.paceMetersPerSecond)
        val overlay = requireNotNull(overlayState.overlay.value)
        assertThat(overlay.pins.map { it.id }).containsExactly("a", "b", "c").inOrder()
        assertThat(overlay.returnsToStart).isTrue()

        viewModel.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.HIKING))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.travelMode).isEqualTo(TrailTravelMode.HIKING)
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.HIKING))
        assertThat(draft.currentStoredDraft.travelMode).isEqualTo(TrailTravelMode.HIKING)
    }

    @Test
    fun aRestoredWalkingDraftRoutesEveryLegInWalking() = runTest(testDispatcher) {
        val router = modeRouter()
        openMaker(
            router,
            FakeTrailDraftRepository(
                initialDraft = StoredTrailDraft(
                    waypoints = stops,
                    returnsToStart = true,
                    travelMode = TrailTravelMode.WALKING
                )
            )
        )

        assertThat(router.requestedLegs.map { it.second }.distinct()).containsExactly(TrailTravelMode.WALKING)
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.WALKING))
    }

    @Test
    fun leavingAModeCancelsItsQuestionAndItsAnswerNeverLandsOnTheNewModesLegs() = runTest(testDispatcher) {
        val hikingAnswers = CompletableDeferred<Unit>()
        var cancelledHikingQuestions = 0
        val router = modeRouter().apply {
            val routed = handler
            handler = { ends, mode ->
                if (mode == TrailTravelMode.HIKING) {
                    try {
                        hikingAnswers.await()
                    } catch (cancelled: CancellationException) {
                        cancelledHikingQuestions += 1
                        throw cancelled
                    }
                }
                routed(ends, mode)
            }
        }
        val viewModel = openMaker(router)
        assertThat(viewModel.uiState.value.isRouting).isTrue()

        viewModel.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
        advanceUntilIdle()
        hikingAnswers.complete(Unit)
        advanceUntilIdle()

        // One leg is asked at a time: the hiking one under way was cancelled, the rest never asked.
        assertThat(cancelledHikingQuestions).isEqualTo(1)
        assertThat(router.requestedLegs.count { it.second == TrailTravelMode.HIKING }).isEqualTo(1)
        assertThat(viewModel.uiState.value.isRouting).isFalse()
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.WALKING))
    }

    @Test
    fun aWalkingAnswerForAStopMovedMeanwhileNeverLands() = runTest(testDispatcher) {
        val walkingAnswers = CompletableDeferred<Unit>()
        val router = modeRouter().apply {
            val routed = handler
            handler = { ends, mode ->
                walkingAnswers.await()
                routed(ends, mode)
            }
        }
        val viewModel = openMaker(
            router,
            FakeTrailDraftRepository(
                initialDraft = StoredTrailDraft(
                    waypoints = stops,
                    returnsToStart = true,
                    travelMode = TrailTravelMode.WALKING
                )
            )
        )
        val firstAsked = TrailLegEnds.between(south, aside)
        assertThat(router.requestedLegs.map { it.first }).containsExactly(firstAsked)

        // The hut's pin is dragged west while its leg is still being asked.
        val movedHut = aside.copy(latitude = 47.7205, longitude = 12.8250)
        val handler = requireNotNull(overlayState.interactionHandler)
        assertThat(handler.onBeginPinDrag(1)).isTrue()
        handler.onMovePinDrag(movedHut.coordinate)
        handler.onEndPinDrag()
        walkingAnswers.complete(Unit)
        advanceUntilIdle()

        val overlay = requireNotNull(overlayState.overlay.value)
        assertThat(overlay.legs.map { it.ends }).doesNotContain(firstAsked)
        assertThat(overlay.legs.flatMap { it.coordinates }).doesNotContain(aside.coordinate)
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.WALKING, listOf(south, movedHut, north)))
        assertThat(viewModel.uiState.value.isRouting).isFalse()
        assertThat(router.requestedLegs.map { it.second }.distinct()).containsExactly(TrailTravelMode.WALKING)
    }

    @Test
    fun aWalkingOutageWaitsForTryAgainAndRetriesInWalking() = runTest(testDispatcher) {
        var offline = true
        val router = modeRouter().apply {
            val routed = handler
            handler = { ends, mode ->
                if (mode == TrailTravelMode.WALKING && offline) {
                    TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.OFFLINE))
                } else {
                    routed(ends, mode)
                }
            }
        }
        val viewModel = openMaker(router)

        viewModel.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hasRetryableLegs).isTrue()
        assertThat(viewModel.uiState.value.worstLegSnap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.OFFLINE))
        val askedBefore = router.requestedLegs.size

        offline = false
        viewModel.onAction(TrailMakerAction.RetryRefusedLegs)
        advanceUntilIdle()

        assertThat(router.requestedLegs.drop(askedBefore).map { it.second }.distinct())
            .containsExactly(TrailTravelMode.WALKING)
        assertThat(viewModel.uiState.value.hasRetryableLegs).isFalse()
        assertThat(legShapes()).isEqualTo(expectedShapes(TrailTravelMode.WALKING))
    }

    @Test
    fun savingAWalkSavesTheWalkedLineAndItsDistance() = runTest(testDispatcher) {
        val viewModel = openMaker(modeRouter())
        viewModel.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
        advanceUntilIdle()
        val walkedMeters = viewModel.uiState.value.distanceMeters

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()

        val savedId = requireNotNull(viewModel.uiState.value.savedHikeId)
        val saved = requireNotNull(hikeRepository.observeHike(savedId).first())
        assertThat(saved.distanceMeters).isWithin(0.01).of(walkedMeters)
        val walkedLine = expectedShapes(TrailTravelMode.WALKING)
            .flatMapIndexed { index, leg -> if (index == 0) leg else leg.drop(1) }
        assertThat(saved.route.map { GeoCoordinate(it.latitude, it.longitude) }).isEqualTo(walkedLine)
    }

    private companion object {
        const val BEND_DEGREES = 0.002
    }
}
