package app.openhikes.feature.trailmaker

import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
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
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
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
 * An offline area finishing its download under an open drawing: legs drawn without a path are
 * asked again, and nothing else is.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerCoverageRefreshViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val south = TrailWaypoint.at(GeoCoordinate(47.7180, 12.8300), id = "a")
    private val aside = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8350), id = "b")
    private val north = TrailWaypoint.at(GeoCoordinate(47.7220, 12.8300), id = "c")
    private val outward = TrailLegEnds.between(south, aside)
    private val onward = TrailLegEnds.between(aside, north)
    private val bend = GeoCoordinate(47.7195, 12.8310)
    private val noPath = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)

    private val drawing = StoredTrailDraft(waypoints = listOf(south, aside, north))
    private val draftRepository = FakeTrailDraftRepository(initialDraft = drawing)
    private val hikeRepository = FakeHikeRepository()
    private val overlayState = TrailDraftOverlayState()
    private val claimCoordinator = MapClaimCoordinator()
    private val coverage = FakeTrailGraphCoverage()

    /** Legs the graph holds a path for; every other leg comes back with no mapped path. */
    private val mapped = mutableSetOf<TrailLegEnds>()

    /**
     * A leg asked while its gate is set waits for it, with the answer the graph gave when it was
     * asked, as a router reading the graph before an area lands does.
     */
    private val gates = mutableMapOf<TrailLegEnds, CompletableDeferred<Unit>>()

    private val router = FakeTrailLegRouter(
        handler = { ends, _ ->
            val answer = if (ends in mapped) pathAround(ends) else TrailLegRoute.straight(ends, noPath)
            gates[ends]?.await()
            answer
        }
    )

    private fun pathAround(ends: TrailLegEnds): TrailLegRoute = TrailLegRoute(
        coordinates = listOf(ends.start, bend, ends.end),
        distanceMeters = RouteGeometry.distanceMeters(ends.start, bend) + RouteGeometry.distanceMeters(bend, ends.end),
        snap = TrailLegSnap.Snapped
    )

    private fun asked(ends: TrailLegEnds): Int = router.requestedLegs.count { it.first == ends }

    private fun TestScope.openMaker(hikes: HikeRepository = hikeRepository): TrailMakerViewModel {
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = draftRepository,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = coverage,
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = claimCoordinator,
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        // Opening frames the drawing; a refreshed leg must not move the camera again.
        claimCoordinator.pendingCameraCommand.value?.let { claimCoordinator.consumeCameraCommand(it.id) }
        return viewModel
    }

    private fun TrailMakerViewModel.snapArrivingAt(waypointId: String): TrailLegSnap? =
        uiState.value.rows.first { it.waypointId == waypointId }.arrivingSnap

    @Test
    fun aLegWithNoMappedPathFollowsTheDownloadedAreaWithoutAStopBeingMoved() = runTest(testDispatcher) {
        mapped += onward
        val viewModel = openMaker()
        val before = viewModel.uiState.value
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(noPath)
        assertThat(before.worstLegSnap).isEqualTo(noPath)
        assertThat(before.followsPathsFromOfflineMaps).isFalse()

        mapped += outward
        coverage.install(outward)
        advanceUntilIdle()

        val after = viewModel.uiState.value
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
        assertThat(after.worstLegSnap).isNull()
        assertThat(after.distanceMeters)
            .isWithin(0.01)
            .of(before.distanceMeters - outward.straightDistanceMeters + pathAround(outward).distanceMeters)
        assertThat(after.rows.first { it.waypointId == "b" }.distanceMeters)
            .isWithin(0.01)
            .of(pathAround(outward).distanceMeters)
        assertThat(requireNotNull(after.travelTimeSeconds)).isGreaterThan(requireNotNull(before.travelTimeSeconds))
        assertThat(after.followsPathsFromOfflineMaps).isTrue()
        assertThat(overlayState.overlay.value?.legs?.first()?.coordinates)
            .containsExactly(outward.start, bend, outward.end)
            .inOrder()
        assertThat(asked(outward)).isEqualTo(2)
        assertThat(asked(onward)).isEqualTo(1)
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
        assertThat(draftRepository.currentStoredDraft.waypoints).isEqualTo(drawing.waypoints)

        // Said once, until the hiker next changes the drawing.
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isFalse()
    }

    @Test
    fun anAreaElsewhereAnAreaRemovedAndASnappedLegAskNothingAgain() = runTest(testDispatcher) {
        mapped += onward
        val viewModel = openMaker()

        coverage.install(TrailLegEnds(GeoCoordinate(40.41, -3.71), GeoCoordinate(40.42, -3.70)))
        advanceUntilIdle()
        coverage.remove(outward)
        advanceUntilIdle()

        assertThat(asked(outward)).isEqualTo(1)
        assertThat(asked(onward)).isEqualTo(1)
        // Only the leg drawn without a path is looked at, never the one that follows a path.
        assertThat(coverage.asked.map { it.first }.toSet()).containsExactly(outward)
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(noPath)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isFalse()
    }

    @Test
    fun anAreaReachingPartOfTheDrawingAsksOnlyForTheLegsItReaches() = runTest(testDispatcher) {
        val viewModel = openMaker()

        mapped += setOf(outward, onward)
        coverage.install(outward)
        advanceUntilIdle()

        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
        assertThat(viewModel.snapArrivingAt("c")).isEqualTo(noPath)
        assertThat(asked(outward)).isEqualTo(2)
        assertThat(asked(onward)).isEqualTo(1)
    }

    @Test
    fun straightLinesTheHikerAskedForStayStraight() = runTest(testDispatcher) {
        val straight = FakeTrailDraftRepository(initialDraft = drawing.copy(snapsToPaths = false))
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = straight,
            hikeRepository = hikeRepository,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = coverage,
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = claimCoordinator,
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()

        mapped += setOf(outward, onward)
        coverage.install(outward, onward)
        advanceUntilIdle()

        assertThat(router.requestedLegs).isEmpty()
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Freehand)
        assertThat(viewModel.snapArrivingAt("c")).isEqualTo(TrailLegSnap.Freehand)
    }

    @Test
    fun anUpdatedAreaAsksAgainForALegTheFirstDownloadHadNoPathFor() = runTest(testDispatcher) {
        val viewModel = openMaker()

        coverage.install(outward)
        advanceUntilIdle()
        assertThat(asked(outward)).isEqualTo(2)
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(noPath)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isFalse()

        mapped += outward
        coverage.install(outward)
        advanceUntilIdle()

        assertThat(asked(outward)).isEqualTo(3)
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isTrue()
    }

    @Test
    fun anAnswerFromTheGraphBeforeTheDownloadEndedIsAskedAgain() = runTest(testDispatcher) {
        val firstAnswer = CompletableDeferred<Unit>()
        gates[outward] = firstAnswer
        val viewModel = openMaker()
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Routing)

        // The area lands while the leg is still being worked out over the old graph, whose answer
        // then comes back with no path.
        mapped += outward
        coverage.install(outward)
        advanceUntilIdle()
        gates.remove(outward)
        firstAnswer.complete(Unit)
        advanceUntilIdle()

        assertThat(asked(outward)).isEqualTo(2)
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isTrue()
    }

    @Test
    fun aSecondDownloadEndingWhileALegIsAskedAgainDropsTheOlderAnswer() = runTest(testDispatcher) {
        val viewModel = openMaker()
        val older = CompletableDeferred<Unit>()
        gates[outward] = older

        coverage.install(outward)
        advanceUntilIdle()
        assertThat(asked(outward)).isEqualTo(2)

        gates.remove(outward)
        mapped += outward
        coverage.install(outward)
        advanceUntilIdle()
        older.complete(Unit)
        advanceUntilIdle()

        assertThat(asked(outward)).isEqualTo(3)
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isTrue()
    }

    @Test
    fun aStopDeletedWhileItsLegIsAskedAgainStaysDeleted() = runTest(testDispatcher) {
        val viewModel = openMaker()
        val answer = CompletableDeferred<Unit>()
        gates[outward] = answer
        mapped += outward

        coverage.install(outward)
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.DeleteStop("b"))
        advanceUntilIdle()
        answer.complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.rows.map { it.waypointId }).containsExactly("a", "c").inOrder()
        assertThat(overlayState.overlay.value?.legs?.map { it.ends })
            .containsExactly(TrailLegEnds.between(south, north))
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isFalse()
    }

    @Test
    fun savingWhileALegIsAskedAgainSavesTheLineAsShown() = runTest(testDispatcher) {
        val viewModel = openMaker()
        val shownDistance = viewModel.uiState.value.distanceMeters
        val answer = CompletableDeferred<Unit>()
        gates[outward] = answer
        mapped += outward

        coverage.install(outward)
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        viewModel.onAction(TrailMakerAction.SaveWithoutPath)
        answer.complete(Unit)
        advanceUntilIdle()

        val saved = hikeRepository.hikes.first().single()
        assertThat(saved.id).isEqualTo(viewModel.uiState.value.savedHikeId)
        assertThat(saved.distanceMeters).isWithin(0.01).of(shownDistance)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isFalse()
    }

    @Test
    fun aDownloadEndingWhileTheDrawingIsSavedIsCaughtUpWhenTheSaveFails() = runTest(testDispatcher) {
        val viewModel = openMaker()
        hikeRepository.nextDrawnTrailSaveFailure = IllegalStateException("disk full")
        val saving = CompletableDeferred<Unit>()
        hikeRepository.drawnTrailSaveGate = saving

        // The area lands while the hike is being written.
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        viewModel.onAction(TrailMakerAction.SaveWithoutPath)
        runCurrent()
        assertThat(viewModel.uiState.value.isSaving).isTrue()
        mapped += outward
        coverage.install(outward)
        runCurrent()
        assertThat(asked(outward)).isEqualTo(1)

        saving.complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.isSaving).isFalse()
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isTrue()
    }

    @Test
    fun aDownloadEndingWhileASavedDrawingIsComparedIsCaughtUpWhenItIsKept() = runTest(testDispatcher) {
        val comparing = CompletableDeferred<Unit>()
        val slowHikes = object : HikeRepository by hikeRepository {
            override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow {
                comparing.await()
                emitAll(hikeRepository.observeHike(hikeId))
            }
        }
        val viewModel = openMaker(slowHikes)
        draftRepository.writeFailure = IOException("Disk full")
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        viewModel.onAction(TrailMakerAction.SaveWithoutPath)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)

        // The hike is deleted from another screen, and the area lands while Try Again looks for it.
        hikeRepository.deleteHike(hikeRepository.hikes.first().single().id)
        viewModel.onRetryClose()
        runCurrent()
        assertThat(viewModel.uiState.value.isClosing).isTrue()
        mapped += outward
        coverage.install(outward)
        runCurrent()
        assertThat(asked(outward)).isEqualTo(1)
        comparing.complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.isEditingEnabled).isTrue()
        assertThat(viewModel.uiState.value.showNameDialog).isTrue()
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
    }

    @Test
    fun aDownloadEndingWhileASaveWaitsIsCaughtUpWhenTheWayBackStopsTheSave() = runTest(testDispatcher) {
        val viewModel = openMaker()
        val wayBack = TrailLegEnds.between(north, south)
        val saving = CompletableDeferred<Unit>()
        gates[wayBack] = saving

        // The save waits for the way back, and the area lands meanwhile.
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        runCurrent()
        assertThat(viewModel.uiState.value.isSaving).isTrue()
        mapped += outward
        coverage.install(outward)
        runCurrent()
        assertThat(asked(outward)).isEqualTo(1)

        // The way back has no mapped path either, so the save stops to show it.
        gates.remove(wayBack)
        saving.complete(Unit)
        advanceUntilIdle()

        assertThat(hikeRepository.hikes.first()).isEmpty()
        assertThat(viewModel.uiState.value.isSaving).isFalse()
        assertThat(viewModel.uiState.value.returnRow?.wayBackSnap).isEqualTo(noPath)
        assertThat(viewModel.snapArrivingAt("b")).isEqualTo(TrailLegSnap.Snapped)
        assertThat(viewModel.uiState.value.followsPathsFromOfflineMaps).isTrue()
    }

    @Test
    fun aLegWithNoAnswerBeforeTheSaveStoppedIsAskedAgainOnlyForAnAreaThatCameAfterIt() = runTest(testDispatcher) {
        mapped += setOf(outward, onward)
        val viewModel = openMaker()
        val wayBack = TrailLegEnds.between(north, south)
        gates[wayBack] = CompletableDeferred()
        // An area finishes downloading while Trail Maker is open, and the leg is asked over it.
        coverage.install(wayBack)
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()

        advanceUntilIdle()

        val refused = TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE)
        assertThat(viewModel.uiState.value.isSaving).isFalse()
        assertThat(viewModel.uiState.value.returnRow?.wayBackSnap).isEqualTo(refused)
        assertThat(asked(wayBack)).isEqualTo(1)

        gates.remove(wayBack)
        mapped += wayBack
        coverage.install(wayBack)
        advanceUntilIdle()

        assertThat(asked(wayBack)).isEqualTo(2)
        assertThat(viewModel.uiState.value.returnRow?.wayBackSnap).isEqualTo(TrailLegSnap.Snapped)
    }
}
