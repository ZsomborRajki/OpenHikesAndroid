package app.openhikes.feature.trailmaker

import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Leaving Trail Maker through Keep for Later, Discard, or a finished save only once the stored
 * draft says the same thing, and staying open with Try Again when storage refuses.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerCloseViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val startCoord = GeoCoordinate(47.7200, 12.8200)
    private val midCoord = GeoCoordinate(47.7240, 12.8260)
    private val endCoord = GeoCoordinate(47.7280, 12.8320)

    @Test
    fun keepForLaterStaysOpenUntilTheDrawingIsWritten() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()

        // The third stop's write is refused while drawing, so the stored draft still has two.
        draftRepo.writeFailure = IOException("Disk full")
        addDroppedStop(vm, overlayState, midCoord)
        advanceUntilIdle()
        assertThat(vm.uiState.value.closeFailure).isNull()

        vm.onCloseRequested()
        vm.onKeepForLater()
        advanceUntilIdle()

        assertThat(vm.uiState.value.closeCompleted).isFalse()
        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.KEEP_FOR_LATER)
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(vm.uiState.value.rows.count { !it.isOpen }).isEqualTo(3)
        assertThat(draftRepo.currentStoredDraft.waypoints).hasSize(2)

        // Try Again writes the drawing as it is now, and only then leaves.
        draftRepo.writeFailure = null
        vm.onRetryClose()
        advanceUntilIdle()

        assertThat(vm.uiState.value.closeCompleted).isTrue()
        assertThat(vm.uiState.value.closeFailure).isNull()
        assertThat(draftRepo.currentStoredDraft.waypoints.map { it.coordinate })
            .containsExactly(startCoord, endCoord, midCoord)
            .inOrder()
    }

    @Test
    fun backWritesADrawingStorageRefusedBeforeItLeaves() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        draftRepo.writeFailure = IOException("Disk full")
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()
        assertThat(vm.uiState.value.isDrawingUnstored).isTrue()

        // Still refused: the drawing on screen is the only one there is, so it stays.
        var closedAtOnce = 0
        vm.onBackRequested { closedAtOnce += 1 }
        advanceUntilIdle()
        assertThat(vm.uiState.value.closeCompleted).isFalse()
        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.KEEP_FOR_LATER)

        vm.onAction(TrailMakerAction.DismissCloseFailure)
        draftRepo.writeFailure = null
        vm.onBackRequested { closedAtOnce += 1 }
        advanceUntilIdle()
        assertThat(vm.uiState.value.closeCompleted).isTrue()
        assertThat(closedAtOnce).isEqualTo(0)
        assertThat(draftRepo.currentStoredDraft.waypoints).hasSize(2)
    }

    @Test
    fun aDrawingKeptAfterARefusedWriteIsStoredWhenTrailMakerIsAskedForAgain() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        draftRepo.writeFailure = IOException("Disk full")
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()
        assertThat(vm.uiState.value.isDrawingUnstored).isTrue()
        draftRepo.writeFailure = null
        vm.onCloseRequested()
        vm.onKeepForLater()
        advanceUntilIdle()
        assertThat(vm.uiState.value.closeCompleted).isTrue()

        vm.onReturnedTo()
        advanceUntilIdle()

        assertThat(vm.uiState.value.isDrawingUnstored).isFalse()
        // Nothing is left to write, so a storage that refuses again does not hold Back.
        draftRepo.writeFailure = IOException("Disk full")
        var closedCount = 0
        vm.onBackRequested { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(1)
        assertThat(vm.uiState.value.closeFailure).isNull()
        assertThat(draftRepo.currentStoredDraft.waypoints).hasSize(2)
    }

    @Test
    fun aLaterChangeThatIsStoredLetsBackLeaveAtOnceAgain() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, overlayState = overlayState)
        advanceUntilIdle()
        draftRepo.writeFailure = IOException("Disk full")
        addDroppedStop(vm, overlayState, startCoord)
        advanceUntilIdle()
        draftRepo.writeFailure = null
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()

        assertThat(vm.uiState.value.isDrawingUnstored).isFalse()
        var closedCount = 0
        vm.onBackRequested { closedCount += 1 }
        assertThat(closedCount).isEqualTo(1)
    }

    @Test
    fun discardStaysOpenWithTheDrawingWhenTheStoredDraftCannotBeCleared() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()

        draftRepo.writeFailure = IOException("Disk full")
        vm.onCloseRequested()
        vm.onDiscardTrail()
        advanceUntilIdle()

        // The discard did not happen, so the drawing that would come back stays on screen.
        assertThat(vm.uiState.value.closeCompleted).isFalse()
        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.DISCARD)
        assertThat(vm.uiState.value.rows.count { !it.isOpen }).isEqualTo(2)
        assertThat(overlayState.overlay.value?.pins).hasSize(2)
        assertThat(draftRepo.currentStoredDraft.waypoints).hasSize(2)

        // Keep Drawing leaves the hiker editing the same drawing.
        vm.onAction(TrailMakerAction.DismissCloseFailure)
        assertThat(vm.uiState.value.closeFailure).isNull()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()

        draftRepo.writeFailure = null
        vm.onCloseRequested()
        vm.onDiscardTrail()
        advanceUntilIdle()

        assertThat(vm.uiState.value.closeCompleted).isTrue()
        assertThat(draftRepo.currentStoredDraft.isEmpty).isTrue()
        assertThat(vm.uiState.value.isEmpty).isTrue()
    }

    @Test
    fun savedTrailWhoseDrawingCannotBeClearedWaitsForTryAgainBeforeOpening() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val hikeRepo = FakeHikeRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, hikeRepository = hikeRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()

        draftRepo.writeFailure = IOException("Disk full")
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onAction(TrailMakerAction.UpdateNameDraft("Saturday Ridge"))
        vm.onConfirmSave()
        advanceUntilIdle()

        // The hike is in My Hikes, but the editor does not leave while its drawing would come back.
        assertThat(vm.uiState.value.savedHikeId).isNull()
        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        assertThat(vm.uiState.value.isSaving).isFalse()
        assertThat(draftRepo.currentStoredDraft.waypoints).hasSize(2)
        val saved = hikeRepo.hikes.first().single()
        assertThat(saved.title).isEqualTo("Saturday Ridge")

        draftRepo.writeFailure = null
        vm.onRetryClose()
        advanceUntilIdle()

        assertThat(vm.uiState.value.savedHikeId).isEqualTo(saved.id)
        assertThat(draftRepo.currentStoredDraft.isEmpty).isTrue()
        assertThat(hikeRepo.hikes.first()).hasSize(1)
    }

    @Test
    fun aSavedHikeDeletedBeforeItIsFirstReadIsNotOpened() = runTest(testDispatcher) {
        val backing = FakeHikeRepository()
        val firstRead = CompletableDeferred<Unit>()
        val slowHikes = object : HikeRepository by backing {
            override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow {
                firstRead.await()
                emitAll(backing.observeHike(hikeId))
            }
        }
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(FakeTrailDraftRepository(), hikeRepository = slowHikes, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onConfirmSave()
        advanceUntilIdle()
        val saved = requireNotNull(vm.uiState.value.savedHikeId)

        backing.deleteHike(saved)
        firstRead.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.savedHikeId).isNull()
        assertThat(vm.uiState.value.closeCompleted).isTrue()
    }

    @Test
    fun savingTheUnchangedDrawingAgainAfterKeepDrawingFinishesTheClearInsteadOfASecondHike() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val hikeRepo = FakeHikeRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, hikeRepository = hikeRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()

        draftRepo.writeFailure = IOException("Disk full")
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onAction(TrailMakerAction.UpdateNameDraft("Saturday Ridge"))
        vm.onConfirmSave()
        advanceUntilIdle()
        vm.onAction(TrailMakerAction.DismissCloseFailure)
        assertThat(vm.uiState.value.closeFailure).isNull()
        val saved = hikeRepo.hikes.first().single()

        // Save on the same drawing offers the clear again, not the name dialog for a new hike.
        draftRepo.writeFailure = null
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        advanceUntilIdle()
        assertThat(vm.uiState.value.showNameDialog).isFalse()
        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        vm.onRetryClose()
        advanceUntilIdle()

        assertThat(vm.uiState.value.savedHikeId).isEqualTo(saved.id)
        assertThat(hikeRepo.hikes.first()).hasSize(1)
        assertThat(draftRepo.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun changingTheDrawingAfterASavedClearFailureSavesItAsANewHike() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val hikeRepo = FakeHikeRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, hikeRepository = hikeRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        addDroppedStop(vm, overlayState, endCoord)
        advanceUntilIdle()

        draftRepo.writeFailure = IOException("Disk full")
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onConfirmSave()
        advanceUntilIdle()
        vm.onAction(TrailMakerAction.DismissCloseFailure)
        draftRepo.writeFailure = null

        addDroppedStop(vm, overlayState, GeoCoordinate(endCoord.latitude + 0.002, endCoord.longitude))
        advanceUntilIdle()
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        advanceUntilIdle()

        assertThat(vm.uiState.value.showNameDialog).isTrue()
        assertThat(vm.uiState.value.closeFailure).isNull()
    }

    @Test
    fun freezesEditsWhileADiscardIsBeingWritten() = runTest(testDispatcher) {
        val clearGate = CompletableDeferred<Unit>()
        val backing = FakeTrailDraftRepository()
        val gatedRepo = object : TrailDraftRepository by backing {
            override suspend fun clearDraft(): Result<Unit> {
                clearGate.await()
                return backing.clearDraft()
            }
        }
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = gatedRepo, overlayState = overlayState)
        advanceUntilIdle()
        addDroppedStop(vm, overlayState, startCoord)
        advanceUntilIdle()

        vm.onCloseRequested()
        vm.onDiscardTrail()
        advanceUntilIdle()
        assertThat(vm.uiState.value.isClosing).isTrue()
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()

        // A stop added now would be written after the clear and bring the drawing back.
        addDroppedStop(vm, overlayState, endCoord)
        clearGate.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.closeCompleted).isTrue()
        assertThat(backing.currentStoredDraft.isEmpty).isTrue()
    }

    private fun addDroppedStop(vm: TrailMakerViewModel, overlayState: TrailDraftOverlayState, coord: GeoCoordinate) {
        requireNotNull(overlayState.interactionHandler).onDropPin(coord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
    }

    private fun createViewModel(
        draftRepository: TrailDraftRepository,
        hikeRepository: HikeRepository = FakeHikeRepository(),
        overlayState: TrailDraftOverlayState
    ): TrailMakerViewModel = TrailMakerViewModel(
        trailDraftRepository = draftRepository,
        hikeRepository = hikeRepository,
        userSettingsRepository = FakeUserSettingsRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        trailLegRouter = FakeTrailLegRouter(),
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
}
