package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStroke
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
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * *Back to Start* and *Close Loop*: a drawn route that returns to where it began, with the way back
 * routed like every other leg and flagged when it could not follow a mapped path.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerLoopViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val south = TrailWaypoint.at(GeoCoordinate(47.7180, 12.8300), name = "Thumsee", id = "a")
    private val aside = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8350), name = "Hut", id = "b")
    private val north = TrailWaypoint.at(GeoCoordinate(47.7220, 12.8300), name = "Viewpoint", id = "c")
    private val besideTheStart = GeoCoordinate(47.7185, 12.8300)
    private val far = GeoCoordinate(47.7300, 12.8400)
    private val wayBack = TrailLegEnds.between(north, south)

    private val draftRepository = FakeTrailDraftRepository(
        initialDraft = StoredTrailDraft(waypoints = listOf(south, aside, north))
    )
    private val hikeRepository = FakeHikeRepository()
    private val overlayState = TrailDraftOverlayState()

    private fun TestScope.openMaker(
        router: FakeTrailLegRouter = FakeTrailLegRouter(),
        draft: FakeTrailDraftRepository = draftRepository,
        graph: FakeTrailGraphProvider = FakeTrailGraphProvider(isAvailable = false)
    ): TrailMakerViewModel {
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = draft,
            hikeRepository = hikeRepository,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = graph,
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

    @Test
    fun backToStartClosesTheRouteAndRoutesTheWayBackLikeAnyLeg() = runTest(testDispatcher) {
        val router = FakeTrailLegRouter()
        val viewModel = openMaker(router)
        val open = viewModel.uiState.value.distanceMeters
        assertThat(viewModel.uiState.value.returnRow).isEqualTo(TrailReturnRowState(isClosed = false))
        assertThat(viewModel.uiState.value.rows.last().role).isEqualTo(TrailStopRole.End)
        val askedBefore = router.requestedLegs.size

        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        val returnRow = requireNotNull(state.returnRow)
        assertThat(returnRow.isClosed).isTrue()
        assertThat(returnRow.wayBackSnap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(returnRow.loopDistanceMeters).isWithin(0.1).of(state.distanceMeters)
        assertThat(state.distanceMeters).isWithin(0.1).of(open + wayBack.straightDistanceMeters)
        assertThat(state.rows.last().role).isEqualTo(TrailStopRole.Stop(2))
        assertThat(router.requestedLegs.drop(askedBefore).map { it.first }).containsExactly(wayBack)
        val overlay = requireNotNull(overlayState.overlay.value)
        assertThat(overlay.returnsToStart).isTrue()
        assertThat(overlay.legs.last().ends).isEqualTo(wayBack)
        assertThat(draftRepository.currentStoredDraft.returnsToStart).isTrue()
    }

    @Test
    fun aWayBackWithNoMappedPathIsFlaggedAndRemovingItOpensTheRouteAgain() = runTest(testDispatcher) {
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                val unmapped = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)
                TrailLegRoute.straight(ends, if (ends == wayBack) unmapped else TrailLegSnap.Snapped)
            }
        )
        val viewModel = openMaker(router)

        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.returnRow?.wayBackSnap)
            .isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        assertThat(viewModel.uiState.value.worstLegSnap).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))

        viewModel.onAction(TrailMakerAction.SetReturnsToStart(false))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.returnRow).isEqualTo(TrailReturnRowState(isClosed = false))
        assertThat(overlayState.overlay.value?.legs).hasSize(2)
        assertThat(viewModel.uiState.value.worstLegSnap).isNull()
        assertThat(draftRepository.currentStoredDraft.returnsToStart).isFalse()
    }

    @Test
    fun aWayBackDrawnBeforeTheRouterGotToItIsNotAskedAbout() = runTest(testDispatcher) {
        val paths = CompletableDeferred<Unit>()
        val firstAnswer = CompletableDeferred<Unit>()
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                firstAnswer.await()
                TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
            }
        )
        val reading = FakeTrailGraphProvider(assembledOverride = {
            paths.await()
            AssembledTrailGraph(graph = null)
        })
        val viewModel = openMaker(router, graph = reading)
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        val drawn = TrailStroke(listOf(north.coordinate, GeoCoordinate(47.7190, 12.8280), south.coordinate), 25.0)
        viewModel.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler).onStroke(drawn)

        firstAnswer.complete(Unit)
        advanceUntilIdle()

        assertThat(router.requestedLegs.map { it.first }).doesNotContain(wayBack)
        assertThat(overlayState.overlay.value?.legs?.last()?.coordinates).isEqualTo(drawn.coordinates)
        assertThat(draftRepository.currentStoredDraft.waypoints).hasSize(3)
        assertThat(draftRepository.currentStoredDraft.returnsToStart).isTrue()
        assertThat(draftRepository.currentStoredDraft.chosenLegs.last().coordinates).isEqualTo(drawn.coordinates)
    }

    @Test
    fun aRouteOfTwoPointsOffersNoWayBack() = runTest(testDispatcher) {
        val twoPoints = FakeTrailDraftRepository(initialDraft = StoredTrailDraft(waypoints = listOf(south, north)))
        val viewModel = openMaker(draft = twoPoints)

        assertThat(viewModel.uiState.value.returnRow).isNull()
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.returnRow).isNull()
        assertThat(overlayState.overlay.value?.legs).hasSize(1)
    }

    @Test
    fun aPinDroppedBesideTheStartClosesTheLoopAndLeavesNothingBehind() = runTest(testDispatcher) {
        val viewModel = openMaker()
        val handler = requireNotNull(overlayState.interactionHandler)

        handler.onDropPin(far, legEnds = null)
        assertThat(viewModel.uiState.value.placeCard?.offersClosingLoop).isFalse()
        // A card that does not offer the loop cannot be made to close it.
        viewModel.onAction(TrailMakerAction.CloseLoopFromPlaceCard)
        assertThat(viewModel.uiState.value.returnRow?.isClosed).isFalse()
        assertThat(viewModel.uiState.value.placeCard).isNotNull()

        // A pin beside the start previews the way back while Close Loop leads, and carries Add Stop's hint.
        handler.onDropPin(besideTheStart, legEnds = null)
        assertThat(viewModel.uiState.value.placeCard?.offersClosingLoop).isTrue()
        assertThat(viewModel.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = false))
        assertThat(overlayState.overlay.value?.previewCoordinates)
            .containsExactly(north.coordinate, south.coordinate)
            .inOrder()
        viewModel.onAction(TrailMakerAction.CloseLoopFromPlaceCard)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.returnRow?.isClosed).isTrue()
        assertThat(viewModel.uiState.value.placeCard).isNull()
        assertThat(overlayState.overlay.value?.droppedPin).isNull()
        assertThat(overlayState.overlay.value?.previewCoordinates).isEmpty()
        assertThat(viewModel.uiState.value.rows.count { !it.isOpen }).isEqualTo(3)

        // Closed already: a pin beside the start is only a stop before the way back.
        handler.onDropPin(besideTheStart, legEnds = null)
        assertThat(viewModel.uiState.value.placeCard?.offersClosingLoop).isFalse()
        assertThat(viewModel.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = true))
        assertThat(overlayState.overlay.value?.previewCoordinates)
            .containsExactly(north.coordinate, besideTheStart, south.coordinate)
            .inOrder()
    }

    @Test
    fun onlyTheStartsOwnCardOffersToCloseTheLoop() = runTest(testDispatcher) {
        val viewModel = openMaker()
        val handler = requireNotNull(overlayState.interactionHandler)

        handler.onTapStopPin(aside.id)
        assertThat(viewModel.uiState.value.placeCard?.offersClosingLoop).isFalse()
        handler.onTapStopPin(south.id)
        assertThat(viewModel.uiState.value.placeCard?.offersClosingLoop).isTrue()

        viewModel.onAction(TrailMakerAction.CloseLoopFromPlaceCard)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.returnRow?.isClosed).isTrue()
        assertThat(viewModel.uiState.value.placeCard).isNull()
        handler.onTapStopPin(south.id)
        assertThat(viewModel.uiState.value.placeCard?.offersClosingLoop).isFalse()
    }

    @Test
    fun aStopAddedToALoopGoesInBeforeTheWayBack() = runTest(testDispatcher) {
        val viewModel = openMaker()
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()
        val handler = requireNotNull(overlayState.interactionHandler)

        handler.onDropPin(GeoCoordinate(47.7200, 12.8300), legEnds = wayBack)
        assertThat(viewModel.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.Between(TrailStopRole.Stop(2), TrailStopRole.Start))
        assertThat(overlayState.overlay.value?.previewCoordinates)
            .containsExactly(north.coordinate, GeoCoordinate(47.7200, 12.8300), south.coordinate)
            .inOrder()
        viewModel.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        val legs = requireNotNull(overlayState.overlay.value?.legs)
        assertThat(legs).hasSize(4)
        assertThat(legs.last().ends).isEqualTo(TrailLegEnds(GeoCoordinate(47.7200, 12.8300), south.coordinate))
        assertThat(overlayState.overlay.value?.previewCoordinates).isEmpty()
        assertThat(viewModel.uiState.value.returnRow?.isClosed).isTrue()
        assertThat(draftRepository.currentStoredDraft.waypoints).hasSize(4)
        assertThat(draftRepository.currentStoredDraft.returnsToStart).isTrue()

        // A distant drop on a closed loop also lands before the way back rather than into an earlier leg.
        handler.onDropPin(far, legEnds = null)
        assertThat(viewModel.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.End(beforeReturnLeg = true))
        assertThat(overlayState.overlay.value?.previewCoordinates)
            .containsExactly(GeoCoordinate(47.7200, 12.8300), far, south.coordinate)
            .inOrder()
        viewModel.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.legs?.last()?.ends).isEqualTo(TrailLegEnds(far, south.coordinate))
    }

    @Test
    fun aRestoredLoopComesBackClosedAndSavesARouteThatEndsWhereItBegan() = runTest(testDispatcher) {
        val closed = FakeTrailDraftRepository(
            initialDraft = StoredTrailDraft(waypoints = listOf(south, aside, north), returnsToStart = true)
        )
        val viewModel = openMaker(draft = closed)
        assertThat(viewModel.uiState.value.returnRow?.isClosed).isTrue()

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onAction(TrailMakerAction.UpdateNameDraft("Thumsee Round"))
        viewModel.onConfirmSave()
        advanceUntilIdle()

        val savedId = requireNotNull(viewModel.uiState.value.savedHikeId)
        val hike = requireNotNull(hikeRepository.observeHike(savedId).first())
        assertThat(hike.route.first().coordinate).isEqualTo(hike.route.last().coordinate)
        assertThat(hike.route.first().coordinate).isEqualTo(south.coordinate)
        assertThat(closed.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun saveWaitsForTheWayBackToRouteAndKeepsItsPath() = runTest(testDispatcher) {
        val detour = GeoCoordinate(47.7230, 12.8250)
        val answer = CompletableDeferred<Unit>()
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                if (ends == wayBack) {
                    answer.await()
                    TrailLegRoute(
                        coordinates = listOf(north.coordinate, detour, south.coordinate),
                        distanceMeters = 1_400.0,
                        snap = TrailLegSnap.Snapped
                    )
                } else {
                    TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
                }
            }
        )
        val viewModel = openMaker(router)
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onAction(TrailMakerAction.UpdateNameDraft("Thumsee Round"))
        viewModel.onConfirmSave()
        runCurrent()
        // The way back is still being asked: nothing is saved, and the draft takes no edits.
        assertThat(viewModel.uiState.value.savedHikeId).isNull()
        assertThat(viewModel.uiState.value.isEditingEnabled).isFalse()

        answer.complete(Unit)
        advanceUntilIdle()

        val savedId = requireNotNull(viewModel.uiState.value.savedHikeId)
        val hike = requireNotNull(hikeRepository.observeHike(savedId).first())
        assertThat(hike.route.map { it.coordinate }).contains(detour)
        assertThat(hike.route.last().coordinate).isEqualTo(south.coordinate)
    }

    @Test
    fun aWayBackThatFindsNoPathWhileSavingStopsTheSaveUntilTheHikerSavesAgain() = runTest(testDispatcher) {
        val answer = CompletableDeferred<Unit>()
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                if (ends == wayBack) {
                    answer.await()
                    TrailLegRoute.straight(ends, TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
                } else {
                    TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
                }
            }
        )
        val viewModel = openMaker(router)
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        answer.complete(Unit)
        advanceUntilIdle()

        // The straight way back is flagged and the draft is the hiker's again, unsaved.
        assertThat(viewModel.uiState.value.savedHikeId).isNull()
        assertThat(viewModel.uiState.value.returnRow?.wayBackSnap)
            .isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN))
        assertThat(viewModel.uiState.value.isEditingEnabled).isTrue()

        // Saving again, the line known to be straight, keeps it.
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.savedHikeId).isNotNull()
    }

    @Test
    fun theLoopIsNotTouchedWhileTheTrailIsSaving() = runTest(testDispatcher) {
        val viewModel = openMaker()
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        // Saving has begun: the draft no longer takes edits.
        assertThat(viewModel.uiState.value.isEditingEnabled).isFalse()
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        assertThat(viewModel.uiState.value.returnRow?.isClosed).isFalse()
        advanceUntilIdle()
    }
}
