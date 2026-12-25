package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStroke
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
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A save under way holds Back, so it always ends: in the saved hike, in a refusal, or, when the
 * paths of the last legs do not arrive in time, in a warning on a drawing that is still kept.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerSaveWaitViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val start = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8200), name = "Thumsee", id = "a")
    private val end = TrailWaypoint.at(GeoCoordinate(47.7280, 12.8320), name = "Hut", id = "b")
    private val drafts = FakeTrailDraftRepository(StoredTrailDraft(waypoints = listOf(start, end)))
    private val hikes = FakeHikeRepository()
    private val router = FakeTrailLegRouter()
    private val overlayState = TrailDraftOverlayState()
    private var backCount = 0
    private lateinit var latest: TrailMakerViewModel
    private val savedId: HikeId?
        get() = latest.uiState.value.savedHikeId

    @Test
    fun backDuringASaveIsNotAnsweredAndTheSaveOpensItsOneHike() = runTest(testDispatcher) {
        val writing = CompletableDeferred<Unit>()
        hikes.drawnTrailSaveGate = writing
        val maker = openMaker()
        save(maker)
        assertThat(maker.uiState.value.isSaving).isTrue()

        maker.onBackRequested { backCount += 1 }
        advanceUntilIdle()
        assertThat(backCount).isEqualTo(0)

        writing.complete(Unit)
        advanceUntilIdle()

        assertThat(backCount).isEqualTo(0)
        assertThat(savedId).isEqualTo(hikes.hikes.first().single().id)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
        // The hike is still to be opened, and Back would leave without it.
        maker.onBackRequested { backCount += 1 }
        assertThat(backCount).isEqualTo(0)

        // It was opened: Back is the hiker's again.
        maker.consumeNavigation()
        assertThat(savedId).isNull()
        maker.onBackRequested { backCount += 1 }
        assertThat(backCount).isEqualTo(1)
    }

    @Test
    fun aRefusedSaveGivesBackAgain() = runTest(testDispatcher) {
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        val maker = openMaker()
        save(maker)

        assertThat(maker.uiState.value.holdsBack).isFalse()
        assertThat(maker.uiState.value.hasUnseenStop).isTrue()
        maker.onStopSeen()
        assertThat(maker.uiState.value.hasUnseenStop).isFalse()
        maker.onBackRequested { backCount += 1 }
        assertThat(backCount).isEqualTo(1)
        assertThat(drafts.currentStoredDraft.waypoints).containsExactly(start, end).inOrder()
    }

    @Test
    fun aLastLegThatNeverArrivesStopsTheSaveWithItsWarningAndGivesBackAgain() = runTest(testDispatcher) {
        router.handler = { _, _ -> awaitCancellation() }
        val maker = openMaker()
        save(maker)
        assertThat(maker.uiState.value.isSaving).isTrue()
        maker.onBackRequested { backCount += 1 }
        assertThat(backCount).isEqualTo(0)

        advanceTimeBy(TrailMakerViewModel.PATHS_WAIT_LIMIT_MILLIS - 1L)
        runCurrent()
        assertThat(maker.uiState.value.isSaving).isTrue()
        advanceUntilIdle()

        val stopped = maker.uiState.value
        assertThat(stopped.holdsBack).isFalse()
        assertThat(stopped.hasUnseenStop).isTrue()
        assertThat(stopped.worstLegSnap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))
        assertThat(stopped.hasRetryableLegs).isTrue()
        assertThat(savedId).isNull()
        assertThat(hikes.hikes.first()).isEmpty()
        maker.onBackRequested { backCount += 1 }
        assertThat(backCount).isEqualTo(1)
        assertThat(drafts.currentStoredDraft.waypoints).containsExactly(start, end).inOrder()

        // Saving again, the line known to be straight, warns of nothing and keeps it.
        save(maker)
        assertThat(savedId).isNotNull()
    }

    @Test
    fun tryAgainAfterTheWaitAsksForTheLegOnceMore() = runTest(testDispatcher) {
        router.handler = { _, _ -> awaitCancellation() }
        val maker = openMaker()
        save(maker)
        advanceUntilIdle()
        router.handler = { ends, _ -> TrailLegRoute.straight(ends, TrailLegSnap.Snapped) }

        maker.onAction(TrailMakerAction.RetryRefusedLegs)
        advanceUntilIdle()

        assertThat(router.requestedLegs.map { it.first })
            .containsExactly(TrailLegEnds.between(start, end), TrailLegEnds.between(start, end))
        assertThat(maker.uiState.value.worstLegSnap).isNull()
        save(maker)
        assertThat(savedId).isNotNull()
    }

    @Test
    fun aDrawnLineWhosePathsNeverArriveIsKeptAsDrawnWhenTheSaveStops() = runTest(testDispatcher) {
        // Off the straight line, though by less than a finger's width.
        val curve = GeoCoordinate(47.7320, 12.8328)
        val beyond = GeoCoordinate(47.7360, 12.8320)
        val maker = openMaker(FakeTrailGraphProvider(assembledOverride = { awaitCancellation() }))
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler)
            .onStroke(TrailStroke(listOf(end.coordinate, curve, beyond), reachMeters = 100.0))
        runCurrent()
        assertThat(maker.uiState.value.isRouting).isTrue()
        save(maker)
        assertThat(maker.uiState.value.isSaving).isTrue()

        advanceUntilIdle()

        assertThat(maker.uiState.value.holdsBack).isFalse()
        assertThat(maker.uiState.value.isRouting).isFalse()
        assertThat(maker.uiState.value.worstLegSnap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))
        assertThat(savedId).isNull()
        assertThat(drafts.currentStoredDraft.waypoints.map { it.coordinate })
            .containsExactly(start.coordinate, end.coordinate, beyond)
            .inOrder()
        assertThat(drafts.currentStoredDraft.chosenLegs.single().coordinates)
            .containsExactly(end.coordinate, curve, beyond)
            .inOrder()

        save(maker)
        assertThat(savedLine()).containsExactly(start.coordinate, end.coordinate, curve, beyond).inOrder()
    }

    @Test
    fun aDrawnLineKeepsItsBendsWhenAStopWasAddedAfterItAndTheSaveStops() = runTest(testDispatcher) {
        val bend = GeoCoordinate(47.7300, 12.8420)
        val beyond = GeoCoordinate(47.7360, 12.8320)
        val last = GeoCoordinate(47.7400, 12.8320)
        val maker = openMaker(FakeTrailGraphProvider(assembledOverride = { awaitCancellation() }))
        maker.onAction(TrailMakerAction.ToggleDrawing)
        val map = requireNotNull(overlayState.interactionHandler)
        map.onStroke(TrailStroke(listOf(end.coordinate, bend, beyond), reachMeters = 100.0))
        runCurrent()
        maker.onAction(TrailMakerAction.ToggleDrawing)
        map.onDropPin(last, legEnds = null)
        maker.onAction(TrailMakerAction.AddStopFromPlaceCard)
        runCurrent()
        save(maker)

        advanceUntilIdle()

        assertThat(maker.uiState.value.holdsBack).isFalse()
        assertThat(maker.uiState.value.worstLegSnap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))
        assertThat(savedId).isNull()
        // Asking for a path again offers one, and leaves the line as it was drawn: off that path.
        maker.onAction(TrailMakerAction.RetryRefusedLegs)
        advanceUntilIdle()
        save(maker)
        assertThat(maker.uiState.value.savePathWarning)
            .isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK))
        maker.onAction(TrailMakerAction.SaveWithoutPath)
        advanceUntilIdle()
        assertThat(savedLine())
            .containsExactly(start.coordinate, end.coordinate, bend, beyond, last)
            .inOrder()
    }

    @Test
    fun aLegAskedAgainWhileItsTimedOutRequestIsStillFinishingIsWaitedFor() = runTest(testDispatcher) {
        val beyond = TrailWaypoint.at(GeoCoordinate(47.7360, 12.8320), name = "Summit", id = "c")
        drafts.saveDraft(StoredTrailDraft(waypoints = listOf(start, end, beyond)))
        val refused = TrailLegEnds.between(start, end)
        val unanswered = TrailLegEnds.between(end, beyond)
        val stillFinishing = CompletableDeferred<Unit>()
        router.handler = { ends, _ ->
            if (ends == unanswered) finishOnlyAfter(stillFinishing)
            TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))
        }
        val maker = openMaker()
        save(maker)
        advanceUntilIdle()
        assertThat(maker.uiState.value.holdsBack).isFalse()

        // Try Again asks for both legs, the first of them while the old request still winds down.
        val answers = mapOf(refused to CompletableDeferred<Unit>(), unanswered to CompletableDeferred())
        val bend = GeoCoordinate(47.7320, 12.8340)
        router.handler = { ends, _ ->
            answers.getValue(ends).await()
            TrailLegRoute(listOf(ends.start, bend, ends.end), distanceMeters = 1_000.0, snap = TrailLegSnap.Snapped)
        }
        maker.onAction(TrailMakerAction.RetryRefusedLegs)
        runCurrent()
        stillFinishing.complete(Unit)
        runCurrent()
        save(maker)
        answers.getValue(refused).complete(Unit)
        runCurrent()

        // The second leg is still straight, and nobody has been told.
        assertThat(maker.uiState.value.isSaving).isTrue()
        assertThat(hikes.hikes.first()).isEmpty()

        answers.getValue(unanswered).complete(Unit)
        runCurrent()
        assertThat(savedLine().count { it == bend }).isEqualTo(2)
    }

    @Test
    fun aSaveRightAfterTheTravelModeChangedWaitsForTheLastLeg() = runTest(testDispatcher) {
        saveWaitsForTheLastLegAfter { it.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING)) }
    }

    @Test
    fun aSaveRightAfterFollowPathsWentOffAndOnWaitsForTheLastLeg() = runTest(testDispatcher) {
        saveWaitsForTheLastLegAfter {
            it.onAction(TrailMakerAction.ToggleSnapToPaths(false))
            it.onAction(TrailMakerAction.ToggleSnapToPaths(true))
        }
    }

    /**
     * [askAgain] has every leg asked for once more, while the request it cancels for the last one is
     * still finishing. The end of that old request is no answer for the leg.
     */
    private suspend fun TestScope.saveWaitsForTheLastLegAfter(askAgain: (TrailMakerViewModel) -> Unit) {
        val beyond = TrailWaypoint.at(GeoCoordinate(47.7360, 12.8320), name = "Summit", id = "c")
        drafts.saveDraft(StoredTrailDraft(waypoints = listOf(start, end, beyond)))
        val first = TrailLegEnds.between(start, end)
        val last = TrailLegEnds.between(end, beyond)
        val stillFinishing = CompletableDeferred<Unit>()
        router.handler = { ends, _ ->
            if (ends == last) finishOnlyAfter(stillFinishing)
            TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
        }
        val maker = openMaker()
        assertThat(maker.uiState.value.isRouting).isTrue()

        val answers = mapOf(first to CompletableDeferred<Unit>(), last to CompletableDeferred())
        val bend = GeoCoordinate(47.7320, 12.8340)
        router.handler = { ends, _ ->
            answers.getValue(ends).await()
            TrailLegRoute(listOf(ends.start, bend, ends.end), distanceMeters = 1_000.0, snap = TrailLegSnap.Snapped)
        }
        askAgain(maker)
        runCurrent()
        stillFinishing.complete(Unit)
        runCurrent()
        answers.getValue(first).complete(Unit)
        runCurrent()
        save(maker)

        assertThat(maker.uiState.value.isSaving).isTrue()
        assertThat(hikes.hikes.first()).isEmpty()

        answers.getValue(last).complete(Unit)
        runCurrent()
        assertThat(savedLine().count { it == bend }).isEqualTo(2)
    }

    /** A request whose work off the main thread goes on for a while after it is cancelled. */
    private suspend fun finishOnlyAfter(work: CompletableDeferred<Unit>) {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { work.await() }
        }
    }

    private suspend fun savedLine(): List<GeoCoordinate> =
        requireNotNull(hikes.observeHike(requireNotNull(savedId)).first()).route.map { it.coordinate }

    /** Names the trail and saves it, as far as that goes without time passing. */
    private fun TestScope.save(maker: TrailMakerViewModel) {
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        runCurrent()
    }

    private fun TestScope.openMaker(
        graph: TrailGraphProvider = FakeTrailGraphProvider(isAvailable = false)
    ): TrailMakerViewModel {
        val maker = TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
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
        latest = maker
        advanceUntilIdle()
        return maker
    }
}
