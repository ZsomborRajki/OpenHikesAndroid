package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.common.storage.LibraryUnavailableException
import app.openhikes.core.data.TrailDraftLoadResult
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftRefusal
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
 * What the hiker does at an awkward moment of saving or leaving: a second tap, another way out, an
 * edit or Back while a refusal is up, or the app gone in the middle. The drawing is never lost,
 * saved twice, or left by two ways at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerExitStatesViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val start = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8200), name = "Thumsee", id = "a")
    private val end = TrailWaypoint.at(GeoCoordinate(47.7280, 12.8320), name = "Hut", id = "b")
    private val beyond = GeoCoordinate(47.7360, 12.8420)
    private val stored = FakeTrailDraftRepository(StoredTrailDraft(waypoints = listOf(start, end)))
    private val clearing = CompletableDeferred<Unit>()
    private var clearCount = 0
    private val slowToClear = object : TrailDraftRepository by stored {
        override suspend fun clearDraft(): Result<Unit> {
            clearCount += 1
            clearing.await()
            return stored.clearDraft()
        }
    }
    private val hikes = FakeHikeRepository()
    private val router = FakeTrailLegRouter()
    private val overlayState = TrailDraftOverlayState()
    private val coordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher))
    private var backCount = 0

    @Test
    fun noOtherWayOutIsTakenWhileTheSaveWaitsForPathsOrWrites() = runTest(testDispatcher) {
        val path = CompletableDeferred<Unit>()
        val writing = CompletableDeferred<Unit>()
        hikes.drawnTrailSaveGate = writing
        router.handler = { ends, _ ->
            path.await()
            TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
        }
        val maker = openMaker()
        save(maker)
        assertThat(maker.uiState.value.isSaving).isTrue()

        tapEverythingAgain(maker)
        path.complete(Unit)
        runCurrent()
        assertThat(maker.uiState.value.isSaving).isTrue()
        tapEverythingAgain(maker)
        assertThat(stored.currentStoredDraft.waypoints).containsExactly(start, end).inOrder()
        writing.complete(Unit)
        advanceUntilIdle()

        assertThat(maker.uiState.value.savedHikeId).isEqualTo(hikes.hikes.first().single().id)
        assertThat(maker.uiState.value.closeCompleted).isFalse()
        assertThat(stored.currentStoredDraft.isEmpty).isTrue()
        assertThat(backCount).isEqualTo(0)
    }

    @Test
    fun aSecondTapOnDiscardWritesAndLeavesOnce() = runTest(testDispatcher) {
        val maker = openMaker(slowToClear)
        maker.onCloseRequested()
        maker.onDiscardTrail()
        runCurrent()

        tapEverythingAgain(maker)
        assertThat(maker.uiState.value.isClosing).isTrue()
        clearing.complete(Unit)
        advanceUntilIdle()

        assertThat(clearCount).isEqualTo(1)
        assertThat(maker.uiState.value.closeCompleted).isTrue()
        assertThat(hikes.hikes.first()).isEmpty()
        assertThat(stored.saveCount).isEqualTo(0)
        assertThat(backCount).isEqualTo(0)
    }

    @Test
    fun aTrailMakerThatIsDoneTakesNothingUntilItsScreenHasGone() = runTest(testDispatcher) {
        val maker = openMaker()
        maker.onCloseRequested()
        maker.onKeepForLater()
        advanceUntilIdle()
        assertThat(maker.uiState.value.closeCompleted).isTrue()

        tapEverythingAgain(maker)
        addStop(maker, beyond)
        advanceUntilIdle()

        assertThat(maker.uiState.value.closeCompleted).isTrue()
        assertThat(maker.uiState.value.holdsBack).isTrue()
        assertThat(stored.currentStoredDraft.waypoints).containsExactly(start, end).inOrder()
        assertThat(hikes.hikes.first()).isEmpty()
        assertThat(backCount).isEqualTo(0)
        maker.consumeNavigation()
        assertThat(maker.uiState.value.holdsBack).isFalse()
    }

    @Test
    fun anEditRightAfterARefusedSaveIsStoredAndSavedByTheNextOne() = runTest(testDispatcher) {
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        val maker = openMaker()
        save(maker)
        assertThat(maker.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)

        addStop(maker, beyond)
        advanceUntilIdle()

        // The edit is no answer to the refusal, which stays up until the hiker has read it.
        assertThat(maker.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        assertThat(stored.currentStoredDraft.waypoints).hasSize(3)
        maker.onAction(TrailMakerAction.DismissRefusal)
        save(maker)
        advanceUntilIdle()
        val hike = requireNotNull(hikes.observeHike(hikes.hikes.first().single().id).first())
        assertThat(hike.route.map { it.coordinate })
            .containsExactly(start.coordinate, end.coordinate, beyond)
            .inOrder()
        assertThat(stored.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun backAfterARefusedSaveAndAnUnstoredEditSaysBothAndKeepsTheDrawing() = runTest(testDispatcher) {
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        val maker = openMaker()
        save(maker)
        stored.writeFailure = IOException("Disk full")
        addStop(maker, beyond)
        advanceUntilIdle()

        maker.onBackRequested { backCount += 1 }
        advanceUntilIdle()

        assertThat(backCount).isEqualTo(0)
        assertThat(maker.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        assertThat(maker.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.KEEP_FOR_LATER)
        maker.onAction(TrailMakerAction.DismissCloseFailure)
        assertThat(maker.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        maker.onAction(TrailMakerAction.DismissRefusal)
        assertThat(maker.uiState.value.isEditingEnabled).isTrue()
        assertThat(maker.uiState.value.rows.count { !it.isOpen }).isEqualTo(3)
    }

    @Test
    fun discardingAfterKeepForLaterWasRefusedLeavesNothingBehind() = runTest(testDispatcher) {
        val maker = openMaker()
        stored.writeFailure = IOException("Disk full")
        maker.onCloseRequested()
        maker.onKeepForLater()
        advanceUntilIdle()
        assertThat(maker.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.KEEP_FOR_LATER)
        stored.writeFailure = null

        maker.onDiscardTrail()
        assertThat(maker.uiState.value.closeFailure).isNull()
        advanceUntilIdle()

        assertThat(maker.uiState.value.closeCompleted).isTrue()
        assertThat(maker.uiState.value.closeFailure).isNull()
        assertThat(stored.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun backLeavesASavedTrailWhoseDrawingCouldNotBeClearedWithTheDrawingStored() = runTest(testDispatcher) {
        val maker = openMaker()
        stored.writeFailure = IOException("Disk full")
        save(maker)
        advanceUntilIdle()
        assertThat(maker.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        assertThat(maker.uiState.value.holdsBack).isFalse()

        assertThat(maker.onBackRequested { backCount += 1 }).isTrue()

        assertThat(backCount).isEqualTo(1)
        assertThat(hikes.hikes.first()).hasSize(1)
        assertThat(stored.currentStoredDraft.waypoints).containsExactly(start, end).inOrder()
    }

    @Test
    fun aSaveRefusedByALibraryThatCouldNotBeOpenedKeepsTheDrawingAndAsksBeforeBack() = runTest(testDispatcher) {
        stored.loadResultOverride = TrailDraftLoadResult.TemporaryStorage
        stored.writeFailure = LibraryUnavailableException()
        hikes.nextDrawnTrailSaveFailure = LibraryUnavailableException()
        val maker = openMaker()
        addStop(maker, start.coordinate)
        addStop(maker, end.coordinate)
        advanceUntilIdle()
        save(maker)

        assertThat(maker.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        assertThat(maker.uiState.value.rows.count { !it.isOpen }).isEqualTo(2)
        maker.onAction(TrailMakerAction.DismissRefusal)
        maker.onBackRequested { backCount += 1 }
        assertThat(maker.uiState.value.showCloseDialog).isTrue()
        maker.onKeepForLater()
        // There is no Try Again for what this launch cannot do.
        maker.onRetryClose()
        advanceUntilIdle()

        assertThat(maker.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY)
        assertThat(maker.uiState.value.isEditingEnabled).isTrue()
        assertThat(maker.uiState.value.closeCompleted).isFalse()
        assertThat(backCount).isEqualTo(0)
        // What the storage could not read is not touched either.
        assertThat(stored.currentStoredDraft.waypoints).containsExactly(start, end).inOrder()
    }

    @Test
    fun theNameQuestionClosesWithoutSavingAndOpensEmptyAgain() = runTest(testDispatcher) {
        val maker = openMaker()
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onAction(TrailMakerAction.UpdateNameDraft("Saturday Ridge"))

        maker.onAction(TrailMakerAction.DismissNameDialog)
        advanceUntilIdle()

        assertThat(maker.uiState.value.showNameDialog).isFalse()
        assertThat(maker.uiState.value.isEditingEnabled).isTrue()
        assertThat(hikes.hikes.first()).isEmpty()
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        assertThat(maker.uiState.value.showNameDialog).isTrue()
        assertThat(maker.nameDraft.value).isEmpty()
    }

    @Test
    fun theAppEndingWhileTheSaveWaitsForPathsSavesNothingAndKeepsTheDrawing() = runTest(testDispatcher) {
        val path = CompletableDeferred<Unit>()
        router.handler = { ends, _ ->
            path.await()
            TrailLegRoute.straight(ends, TrailLegSnap.Snapped)
        }
        val maker = openMaker()
        save(maker)
        assertThat(maker.uiState.value.isSaving).isTrue()

        end(maker)
        path.complete(Unit)
        advanceUntilIdle()

        assertThat(hikes.hikes.first()).isEmpty()
        assertThat(openMaker().uiState.value.rows.mapNotNull { it.waypointId }).containsExactly("a", "b").inOrder()
    }

    @Test
    fun theAppEndingDuringADiscardStillClearsTheDrawing() = runTest(testDispatcher) {
        val maker = openMaker(slowToClear)
        maker.onCloseRequested()
        maker.onDiscardTrail()
        runCurrent()

        end(maker)
        clearing.complete(Unit)
        advanceUntilIdle()

        assertThat(stored.currentStoredDraft.isEmpty).isTrue()
        assertThat(openMaker().uiState.value.isEmpty).isTrue()
    }

    @Test
    fun startingANewTrailHoldsBackAndClearsTheUnreadableDrawingOnce() = runTest(testDispatcher) {
        stored.loadResultOverride = TrailDraftLoadResult.Malformed(IllegalArgumentException("bad json"))
        val maker = openMaker(slowToClear)

        maker.onAction(TrailMakerAction.StartFreshAfterRestoreFailure)
        runCurrent()
        maker.onAction(TrailMakerAction.StartFreshAfterRestoreFailure)
        maker.onAction(TrailMakerAction.RetryRestore)
        tapEverythingAgain(maker)
        assertThat(maker.uiState.value.holdsBack).isTrue()
        clearing.complete(Unit)
        advanceUntilIdle()

        assertThat(clearCount).isEqualTo(1)
        assertThat(backCount).isEqualTo(0)
        assertThat(maker.uiState.value.holdsBack).isFalse()
        assertThat(maker.uiState.value.isEditingEnabled).isTrue()
        assertThat(maker.uiState.value.closeCompleted).isFalse()
    }

    /** Every way to save or to leave, as taps that land while another is still under way. */
    private fun TestScope.tapEverythingAgain(maker: TrailMakerViewModel) {
        maker.onConfirmSave()
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onCloseRequested()
        maker.onKeepForLater()
        maker.onDiscardTrail()
        maker.onRetryClose()
        maker.onAction(TrailMakerAction.SaveWithoutPath)
        assertThat(maker.onBackRequested { backCount += 1 }).isFalse()
        runCurrent()
        assertThat(maker.uiState.value.showNameDialog).isFalse()
        assertThat(maker.uiState.value.showCloseDialog).isFalse()
    }

    /** Names the trail and saves it, as far as that goes without time passing. */
    private fun TestScope.save(maker: TrailMakerViewModel) {
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        maker.onConfirmSave()
        runCurrent()
    }

    private fun addStop(maker: TrailMakerViewModel, coordinate: GeoCoordinate) {
        requireNotNull(overlayState.interactionHandler).onDropPin(coordinate, legEnds = null)
        maker.onAction(TrailMakerAction.AddStopFromPlaceCard)
    }

    /** Android ends the screen and with it the view model. */
    private fun end(maker: TrailMakerViewModel) {
        ViewModelStore().apply { put("maker", maker) }.clear()
    }

    private fun TestScope.openMaker(drafts: TrailDraftRepository = stored): TrailMakerViewModel {
        val maker = TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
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
            draftWriteCoordinator = coordinator,
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return maker
    }
}
