package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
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
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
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
    private var savedId: HikeId? = null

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
        // The save is over: Back is the hiker's again.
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

        // Saving again, the line known to be straight, asks nothing and keeps it.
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
        val beyond = GeoCoordinate(47.7360, 12.8320)
        val maker = openMaker(FakeTrailGraphProvider(assembledOverride = { awaitCancellation() }))
        maker.onAction(TrailMakerAction.ToggleDrawing)
        requireNotNull(overlayState.interactionHandler)
            .onStroke(TrailStroke(listOf(end.coordinate, beyond), reachMeters = 100.0))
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
        assertThat(drafts.currentStoredDraft.chosenLegs).isEmpty()
    }

    @Test
    fun aScreenThatEndsOnceTheHikeIsWrittenLeavesNoDrawingToSaveTwice() = runTest(testDispatcher) {
        val copyingPhotos = CompletableDeferred<Unit>()
        hikes.drawnTrailSaveGate = copyingPhotos
        val store = ViewModelStore()
        val maker = openMaker()
        store.put("maker", maker)
        save(maker)
        assertThat(hikes.hikes.first()).hasSize(1)

        // As when Android ends the activity: nothing Back, or a request, could have waited for.
        store.clear()
        copyingPhotos.complete(Unit)
        advanceUntilIdle()

        assertThat(hikes.hikes.first()).hasSize(1)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
        assertThat(savedId).isNull()
        assertThat(overlayState.overlay.value).isNull()
    }

    /** Names the trail and saves it, as far as that goes without time passing. */
    private fun TestScope.save(maker: TrailMakerViewModel) {
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave { savedId = it }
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
        advanceUntilIdle()
        return maker
    }
}
