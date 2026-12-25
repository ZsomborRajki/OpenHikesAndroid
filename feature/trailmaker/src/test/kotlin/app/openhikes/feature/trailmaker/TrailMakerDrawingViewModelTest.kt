package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceCorridorSearch
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStroke
import app.openhikes.core.model.TrailTravelMode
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerDrawingViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val overlayState = TrailDraftOverlayState()
    private val hikeRepository = FakeHikeRepository()
    private val draft = FakeTrailDraftRepository()
    private val router = FakeTrailLegRouter()
    private val ground = FakeTrailStopGround()
    private val start = GeoCoordinate(47.0, 12.0)
    private val end = GeoCoordinate(47.01, 12.0)
    private val stroke = TrailStroke(listOf(start, start.copy(latitude = 47.005, longitude = 12.0001), end), 30.0)
    private val graph = TrailGraph(
        nodes = listOf(TrailGraphNode(1, 47.0, 12.0), TrailGraphNode(2, 47.01, 12.0)),
        edges = listOf(TrailGraphEdge(TrailGraphEdgeId(42, 0), 1, 2, 1112.0, highway = "path"))
    )

    private fun TestScope.openMaker(provider: FakeTrailGraphProvider): TrailMakerViewModel {
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = draft,
            hikeRepository = hikeRepository,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = provider,
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = ground,
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = TrailDraftWriteCoordinator(this),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun drawsOnlyWhenEnabledAndSavesTheCompleteMatchedPathWithNoShortcutRequests() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val provider = FakeTrailGraphProvider(assembledOverride = {
            gate.await()
            AssembledTrailGraph(graph, null, true)
        })
        ground.along = { line ->
            assertThat(line.size).isGreaterThan(3)
            val hut = TrailPoint("hut", HikeId("none"), line[line.size / 2].coordinate, name = "Hut")
            TrailPlaceCorridorSearch.kept(listOf(hut), line, emptyList())
        }
        val maker = openMaker(provider)
        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onStroke(stroke)
        assertThat(maker.uiState.value.isEmpty).isTrue()
        maker.onAction(TrailMakerAction.ToggleDrawing)
        assertThat(overlayState.overlay.value?.drawing).isTrue()
        handler.onStroke(stroke)
        advanceUntilIdle()
        assertThat(maker.uiState.value.isRouting).isTrue()
        assertThat(draft.currentStoredDraft.chosenLegs.single().coordinates).isEqualTo(stroke.coordinates)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.drawing).isFalse()
        assertThat(draft.currentStoredDraft.waypoints[1].name).isEqualTo("Hut")
        assertThat(draft.currentStoredDraft.chosenLegs).hasSize(2)
        assertThat(router.requestedLegs).isEmpty()
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        advanceUntilIdle()
        val saved = requireNotNull(hikeRepository.observeHike(requireNotNull(maker.uiState.value.savedHikeId)).first())
        assertThat(saved.route.size).isGreaterThan(3)
        assertThat(saved.route.all { it.longitude == 12.0 }).isTrue()
    }

    @Test
    fun aPinOnTheStrokeStaysBetweenStopsWhenMatchingSplitsItsLegWithTheCardOpen() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                gate.await()
                AssembledTrailGraph(graph, null, true)
            })
        )
        ground.along = { line ->
            val hut = TrailPoint("hut", HikeId("none"), line[line.size / 2].coordinate, name = "Hut")
            TrailPlaceCorridorSearch.kept(listOf(hut), line, emptyList())
        }
        val handler = requireNotNull(overlayState.interactionHandler)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        handler.onStroke(stroke)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        advanceUntilIdle()
        val spot = GeoCoordinate(47.0025, 12.00005)
        handler.onDropPin(spot, TrailLegEnds(start, end))

        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(draft.currentStoredDraft.waypoints[1].name).isEqualTo("Hut")
        assertThat(maker.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.Between(TrailStopRole.Start, TrailStopRole.Stop(1)))
        maker.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(draft.currentStoredDraft.waypoints[1].coordinate).isEqualTo(spot)
        assertThat(draft.currentStoredDraft.waypoints.last().coordinate).isEqualTo(end)
    }

    @Test
    fun turningOffFollowPathsLetsSaveProceedWithoutTheOldGraphRead() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val provider = FakeTrailGraphProvider(assembledOverride = {
            gate.await()
            AssembledTrailGraph(graph, null, true)
        })
        val maker = openMaker(provider)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler).onStroke(stroke)
        advanceUntilIdle()
        maker.onAction(TrailMakerAction.ToggleSnapToPaths(false))
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        advanceUntilIdle()

        assertThat(gate.isCompleted).isFalse()
        val saved = requireNotNull(hikeRepository.observeHike(requireNotNull(maker.uiState.value.savedHikeId)).first())
        assertThat(saved.route.map { it.coordinate }).containsExactly(start, end).inOrder()
        assertThat(router.requestedLegs).isEmpty()
    }

    @Test
    fun changingTravelModeRestartsTheReadWithoutWaitingForTheOldOne() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                reads++
                if (reads == 1) gate.await()
                AssembledTrailGraph(graph)
            })
        )
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler).onStroke(stroke)
        advanceUntilIdle()
        assertThat(reads).isEqualTo(1)

        maker.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
        advanceUntilIdle()

        assertThat(gate.isCompleted).isFalse()
        assertThat(reads).isEqualTo(2)
        assertThat(draft.currentStoredDraft.travelMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(overlayState.overlay.value?.legs?.single()?.snap).isEqualTo(TrailLegSnap.Snapped)
    }

    @Test
    fun aTraceThatArrivesDuringPinDragWaitsAndRespectsTheMovedEnd() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                gate.await()
                AssembledTrailGraph(graph)
            })
        )
        maker.onAction(TrailMakerAction.ToggleDrawing)
        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onStroke(stroke)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        assertThat(handler.onBeginPinDrag(1)).isTrue()
        val moved = end.copy(longitude = 12.02)
        handler.onMovePinDrag(moved)
        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.draggedCoordinate).isEqualTo(moved)
        assertThat(maker.uiState.value.isRouting).isTrue()
        handler.onEndPinDrag()
        advanceUntilIdle()
        assertThat(draft.currentStoredDraft.waypoints.last().coordinate).isEqualTo(moved)
        assertThat(draft.currentStoredDraft.chosenLegs).isEmpty()
    }

    @Test
    fun saveWaitsForAStrokeAlreadyOnTheMap() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                gate.await()
                AssembledTrailGraph(graph, null, true)
            })
        )
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler).onStroke(stroke)
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        runCurrent()
        assertThat(maker.uiState.value.savedHikeId).isNull()
        gate.complete(Unit)
        advanceUntilIdle()
        val saved = requireNotNull(hikeRepository.observeHike(requireNotNull(maker.uiState.value.savedHikeId)).first())
        assertThat(saved.route.size).isGreaterThan(3)
    }

    @Test
    fun aStrokeKeepsItsBendsWhenStopsAreAddedWhileItIsMatchedAndTheTrailIsSaved() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val corner = GeoCoordinate(47.005, 12.006)
        val bent = TrailGraph(
            nodes = listOf(start, corner, end).mapIndexed { i, at ->
                TrailGraphNode(i + 1L, at.latitude, at.longitude)
            },
            edges = listOf(start to corner, corner to end).mapIndexed { i, (from, to) ->
                val meters = RouteGeometry.distanceMeters(from, to)
                TrailGraphEdge(TrailGraphEdgeId(42, i), i + 1L, i + 2L, meters, highway = "path")
            }
        )
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                gate.await()
                AssembledTrailGraph(bent, null, true)
            })
        )
        val drawn = TrailStroke(listOf(start, corner.copy(longitude = 12.0061), end), 30.0)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler).onStroke(drawn)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        val beyond = GeoCoordinate(47.02, 12.0)
        val onTheLine = GeoCoordinate(47.0025, 12.003)
        addStop(maker, beyond, legEnds = null)
        addStop(maker, onTheLine, legEnds = TrailLegEnds(start, end))
        advanceUntilIdle()
        assertThat(router.requestedLegs.map { it.first }).containsExactly(TrailLegEnds(end, beyond))
        assertThat(overlayState.overlay.value?.legs?.flatMap { it.coordinates }).contains(drawn.coordinates[1])

        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        runCurrent()
        assertThat(maker.uiState.value.isSaving).isTrue()
        gate.complete(Unit)
        advanceUntilIdle()

        val saved = requireNotNull(hikeRepository.observeHike(requireNotNull(maker.uiState.value.savedHikeId)).first())
        val line = saved.route.map { it.coordinate }
        assertThat(line).containsAtLeast(start, onTheLine, corner, end, beyond).inOrder()
        assertThat(line).doesNotContain(drawn.coordinates[1])
        assertThat(router.requestedLegs.map { it.first }).containsExactly(TrailLegEnds(end, beyond))
    }

    @Test
    fun aStrokeWithNoPathStopsTheSaveOnceAndIsThenSavedAsDrawnBeforeTheLaterStop() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                gate.await()
                AssembledTrailGraph(null, null, true)
            })
        )
        val bent = TrailStroke(listOf(start, GeoCoordinate(47.005, 12.006), end), 30.0)
        val beyond = GeoCoordinate(47.02, 12.0)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler).onStroke(bent)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        addStop(maker, beyond, legEnds = null)
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(maker.uiState.value.savedHikeId).isNull()
        assertThat(maker.uiState.value.hasUnseenStop).isTrue()
        assertThat(maker.uiState.value.worstLegSnap).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK))
        assertThat(overlayState.overlay.value?.legs?.first()?.alternatives).hasSize(1)

        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        advanceUntilIdle()
        val saved = requireNotNull(hikeRepository.observeHike(requireNotNull(maker.uiState.value.savedHikeId)).first())
        assertThat(saved.route.map { it.coordinate }).isEqualTo(bent.coordinates + beyond)
    }

    @Test
    fun aStrokeKeptAsDrawnCanBeTriedAgainWhenTheRouterWasOutOfReach() = runTest(testDispatcher) {
        val offline = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, offline) }
        val maker = openMaker(FakeTrailGraphProvider(assembledOverride = { AssembledTrailGraph(null, null, true) }))
        val bent = TrailStroke(listOf(start, GeoCoordinate(47.005, 12.006), end), 30.0)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler).onStroke(bent)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        addStop(maker, GeoCoordinate(47.02, 12.0), legEnds = null)
        advanceUntilIdle()
        val leg = { requireNotNull(overlayState.overlay.value).legs.first() }
        assertThat(leg().snap).isEqualTo(offline)
        assertThat(leg().coordinates).isEqualTo(bent.coordinates)

        router.requestedLegs.clear()
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, TrailLegSnap.Snapped) }
        maker.onAction(TrailMakerAction.RetryRefusedLegs)
        advanceUntilIdle()

        assertThat(router.requestedLegs.map { it.first }).contains(TrailLegEnds(start, end))
        assertThat(leg().coordinates).isEqualTo(bent.coordinates)
        assertThat(leg().alternatives).hasSize(1)
    }

    @Test
    fun aSaveDoesNotWaitForAStrokeNoLegIsLeftOf() = runTest(testDispatcher) {
        val maker = openMaker(FakeTrailGraphProvider(assembledOverride = { awaitCancellation() }))
        partTheStroke(maker)
        assertThat(maker.uiState.value.isRouting).isFalse()

        val tapped = testDispatcher.scheduler.currentTime
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        advanceUntilIdle()

        assertThat(maker.uiState.value.savedHikeId).isNotNull()
        assertThat(testDispatcher.scheduler.currentTime - tapped).isLessThan(1_000L)
    }

    @Test
    fun aStrokeIsReadAgainOnceTheStopThatPartedItIsGone() = runTest(testDispatcher) {
        var reads = 0
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                reads++
                if (reads == 1) awaitCancellation()
                AssembledTrailGraph(graph)
            })
        )
        val parting = partTheStroke(maker)
        assertThat(reads).isEqualTo(1)

        maker.onAction(TrailMakerAction.DeleteStop(parting))
        advanceUntilIdle()

        assertThat(reads).isEqualTo(2)
        assertThat(overlayState.overlay.value?.legs?.single()?.snap).isEqualTo(TrailLegSnap.Snapped)
        assertThat(draft.currentStoredDraft.chosenLegs.single().coordinates.size).isGreaterThan(2)
    }

    @Test
    fun aStrokeDiscardedBeforeItWasMatchedIsNotDrawnIntoTheNextTrail() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        val maker = openMaker(
            FakeTrailGraphProvider(assembledOverride = {
                gate.await()
                AssembledTrailGraph(graph)
            })
        )
        // Closes the trail without a stop of its own, so nothing about it tells which trail it was for.
        addLoop(maker, start, start.copy(longitude = 12.01), end) {
            maker.onAction(TrailMakerAction.ToggleDrawing)
            requireNotNull(overlayState.interactionHandler).onStroke(TrailStroke(stroke.coordinates.reversed(), 30.0))
        }
        assertThat(maker.uiState.value.isRouting).isTrue()
        maker.onCloseRequested()
        maker.onDiscardTrail()
        advanceUntilIdle()
        assertThat(maker.uiState.value.closeCompleted).isTrue()

        maker.onReturnedTo()
        val elsewhere = listOf(start, start.copy(longitude = 12.01), end).map { it.copy(latitude = it.latitude + 1) }
        addLoop(maker, *elsewhere.toTypedArray()) {
            maker.onAction(TrailMakerAction.SetReturnsToStart(true))
        }
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(maker.uiState.value.isRouting).isFalse()
        val stored = draft.currentStoredDraft
        assertThat(stored.waypoints.map { it.coordinate }).containsExactlyElementsIn(elsewhere).inOrder()
        assertThat(stored.returnsToStart).isTrue()
        assertThat(stored.chosenLegs).isEmpty()
    }

    /** Puts a stop into the stroke and drags it far off, so that no leg follows the stroke. Answers the stop. */
    private fun TestScope.partTheStroke(maker: TrailMakerViewModel): String {
        val handler = requireNotNull(overlayState.interactionHandler)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        handler.onStroke(stroke)
        maker.onAction(TrailMakerAction.ToggleDrawing)
        addStop(maker, stroke.coordinates[1], legEnds = TrailLegEnds(start, end))
        advanceUntilIdle()
        assertThat(maker.uiState.value.isRouting).isTrue()
        assertThat(handler.onBeginPinDrag(1)).isTrue()
        handler.onMovePinDrag(GeoCoordinate(47.005, 12.03))
        handler.onEndPinDrag()
        advanceUntilIdle()
        return draft.currentStoredDraft.waypoints[1].id
    }

    private fun addStop(maker: TrailMakerViewModel, stop: GeoCoordinate, legEnds: TrailLegEnds?) {
        requireNotNull(overlayState.interactionHandler).onDropPin(stop, legEnds)
        maker.onAction(TrailMakerAction.AddStopFromPlaceCard)
    }

    private fun TestScope.addLoop(maker: TrailMakerViewModel, vararg stops: GeoCoordinate, close: () -> Unit) {
        for (stop in stops) addStop(maker, stop, legEnds = null)
        advanceUntilIdle()
        close()
        advanceUntilIdle()
        assertThat(draft.currentStoredDraft.waypoints).hasSize(stops.size)
        assertThat(draft.currentStoredDraft.returnsToStart).isTrue()
    }
}
