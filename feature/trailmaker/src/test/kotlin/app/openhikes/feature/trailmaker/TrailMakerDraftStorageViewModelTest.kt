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
import app.openhikes.core.model.TrailStopRole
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Trail Maker around a stored drawing it could not read or cannot keep: a failed read and retry,
 * unreadable bytes and Start New Trail, a temporary launch, Back, and the planned destination.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerDraftStorageViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val startCoord = GeoCoordinate(47.7200, 12.8200)
    private val midCoord = GeoCoordinate(47.7240, 12.8260)
    private val endCoord = GeoCoordinate(47.7280, 12.8320)

    @Test
    fun readFailureProtectsExistingDraftAndRetryAppendsPendingDestinationOnce() = runTest(testDispatcher) {
        val drawingA = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint.at(startCoord, name = "Thumsee", id = "a"),
                TrailWaypoint.at(midCoord, name = "Kaitl", id = "b")
            ),
            travelMode = TrailTravelMode.WALKING,
            snapsToPaths = false
        )
        val backing = FakeTrailDraftRepository(initialDraft = drawingA)
        var failNextRead = true
        val flakyRepo = object : TrailDraftRepository by backing {
            override suspend fun loadDraft(): TrailDraftLoadResult {
                if (failNextRead) {
                    failNextRead = false
                    return TrailDraftLoadResult.ReadFailed(IOException("transient read error"))
                }
                return backing.loadDraft()
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Overlook")
        }
        val vm = createViewModel(draftRepository = flakyRepo, overlayState = overlayState)
        advanceUntilIdle()

        // Failed read freezes editing, leaves drawing A untouched, and holds the destination back.
        assertThat(vm.uiState.value.restoreFailure).isEqualTo(TrailDraftRestoreFailure.READ_FAILED)
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()
        assertThat(backing.saveCount).isEqualTo(0)
        assertThat(backing.currentStoredDraft).isEqualTo(drawingA)

        // Edits, drops, and close attempts while frozen do not overwrite A.
        overlayState.interactionHandler?.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.HIKING))
        var closedCount = 0
        vm.onCloseRequested { closedCount += 1 }
        vm.onDiscardTrail { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(0)
        assertThat(backing.saveCount).isEqualTo(0)
        assertThat(backing.currentStoredDraft).isEqualTo(drawingA)

        // Retrying succeeds, restores A, and appends the pending destination exactly once.
        vm.onAction(TrailMakerAction.RetryRestore)
        advanceUntilIdle()
        assertThat(vm.uiState.value.restoreFailure).isNull()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(vm.uiState.value.rows.map { it.name }).containsExactly("Thumsee", "Kaitl", "Overlook").inOrder()
        assertThat(backing.currentStoredDraft.waypoints.map { it.name })
            .containsExactly("Thumsee", "Kaitl", "Overlook")
            .inOrder()
        assertThat(backing.saveCount).isEqualTo(1)
    }

    @Test
    fun malformedDraftIsPreservedUntilExplicitStartFreshDecision() = runTest(testDispatcher) {
        var rawMalformedBytes: String? = "{corrupt"
        var clearCount = 0
        var saveCount = 0
        val backing = FakeTrailDraftRepository()
        val malformedRepo = object : TrailDraftRepository by backing {
            override suspend fun loadDraft(): TrailDraftLoadResult = if (rawMalformedBytes != null) {
                TrailDraftLoadResult.Malformed(IllegalArgumentException("bad json"))
            } else {
                backing.loadDraft()
            }

            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                saveCount += 1
                return backing.saveDraft(draft)
            }

            override suspend fun clearDraft(): Result<Unit> {
                clearCount += 1
                rawMalformedBytes = null
                return backing.clearDraft()
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Summit")
        }
        val vm = createViewModel(draftRepository = malformedRepo, overlayState = overlayState)
        advanceUntilIdle()

        assertThat(vm.uiState.value.restoreFailure).isEqualTo(TrailDraftRestoreFailure.MALFORMED)
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()
        assertThat(rawMalformedBytes).isEqualTo("{corrupt")
        assertThat(saveCount).isEqualTo(0)
        assertThat(clearCount).isEqualTo(0)

        // Attempted edits and closes leave malformed bytes untouched.
        overlayState.interactionHandler?.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start)))
        vm.onDiscardTrail {}
        advanceUntilIdle()
        assertThat(rawMalformedBytes).isEqualTo("{corrupt")
        assertThat(saveCount).isEqualTo(0)
        assertThat(clearCount).isEqualTo(0)

        // Explicit Start Fresh clears the malformed row and applies the pending destination once.
        vm.onAction(TrailMakerAction.StartFreshAfterRestoreFailure)
        advanceUntilIdle()
        assertThat(clearCount).isEqualTo(1)
        assertThat(rawMalformedBytes).isNull()
        assertThat(vm.uiState.value.restoreFailure).isNull()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(backing.currentStoredDraft.waypoints.map { it.name }).containsExactly("Summit")
    }

    @Test
    fun temporaryLaunchRefusesKeepForLaterAndLeavesStorageUntouched() = runTest(testDispatcher) {
        var daoWrites = 0
        var daoClears = 0
        val temporaryRepo = object : TrailDraftRepository by FakeTrailDraftRepository() {
            override suspend fun loadDraft(): TrailDraftLoadResult = TrailDraftLoadResult.TemporaryStorage

            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                daoWrites += 1
                return Result.failure(LibraryUnavailableException())
            }

            override suspend fun clearDraft(): Result<Unit> {
                daoClears += 1
                return Result.failure(LibraryUnavailableException())
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Summit")
        }
        val vm = createViewModel(draftRepository = temporaryRepo, overlayState = overlayState)
        advanceUntilIdle()

        assertThat(vm.uiState.value.isTemporaryStorage).isTrue()
        assertThat(vm.uiState.value.restoreFailure).isNull()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(daoWrites).isEqualTo(0)

        overlayState.interactionHandler?.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(daoWrites).isEqualTo(0)

        // Keep for Later never closes as if stored and never touches the DAO.
        var closedCount = 0
        vm.onKeepForLater { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(0)
        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY)
        assertThat(daoWrites).isEqualTo(0)

        // Discard leaves cleanly without calling clearDraft() on the DAO.
        vm.onDiscardTrail { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(1)
        assertThat(daoClears).isEqualTo(0)
    }

    @Test
    fun backAsksBeforeLosingATemporaryDrawingButLeavesAKeptOneAsBefore() = runTest(testDispatcher) {
        val temporaryRepo = FakeTrailDraftRepository().apply {
            loadResultOverride = TrailDraftLoadResult.TemporaryStorage
        }
        val overlayState = TrailDraftOverlayState()
        val temporary = createViewModel(draftRepository = temporaryRepo, overlayState = overlayState)
        advanceUntilIdle()
        var backs = 0

        // Nothing drawn yet: nothing to lose, so Back leaves at once.
        temporary.onBackRequested { backs += 1 }
        assertThat(backs).isEqualTo(1)

        overlayState.interactionHandler?.onDropPin(startCoord, legEnds = null)
        temporary.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        temporary.onBackRequested { backs += 1 }
        assertThat(backs).isEqualTo(1)
        assertThat(temporary.uiState.value.showCloseDialog).isTrue()

        val kept = createViewModel(
            draftRepository = FakeTrailDraftRepository(
                initialDraft = StoredTrailDraft(waypoints = listOf(TrailWaypoint.at(startCoord, id = "a")))
            )
        )
        advanceUntilIdle()
        kept.onBackRequested { backs += 1 }
        assertThat(backs).isEqualTo(2)
        assertThat(kept.uiState.value.showCloseDialog).isFalse()
    }

    @Test
    fun leavingDuringASuspendedRetryLeavesNoDestinationForTheNextEditor() = runTest(testDispatcher) {
        val backing = FakeTrailDraftRepository(
            initialDraft = StoredTrailDraft(waypoints = listOf(TrailWaypoint.at(startCoord, id = "a")))
        )
        var reads = 0
        val retryGate = CompletableDeferred<Unit>()
        val flakyRepo = object : TrailDraftRepository by backing {
            override suspend fun loadDraft(): TrailDraftLoadResult {
                reads += 1
                if (reads == 1) return TrailDraftLoadResult.ReadFailed(IOException("transient read error"))
                retryGate.await()
                return backing.loadDraft()
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Overlook")
        }
        val abandoned = createViewModel(draftRepository = flakyRepo, overlayState = overlayState)
        advanceUntilIdle()
        abandoned.onAction(TrailMakerAction.RetryRestore)
        advanceUntilIdle()
        assertThat(reads).isEqualTo(2)

        ViewModelStore().apply { put("maker", abandoned) }.clear()
        advanceUntilIdle()

        val nextRepo = FakeTrailDraftRepository()
        val next = createViewModel(draftRepository = nextRepo, overlayState = overlayState)
        advanceUntilIdle()
        assertThat(next.uiState.value.isEmpty).isTrue()
        assertThat(nextRepo.saveCount).isEqualTo(0)
        assertThat(backing.currentStoredDraft.waypoints.map { it.id }).containsExactly("a")
    }

    @Test
    fun refusedStartNewTrailSaysSoAndChangesNothing() = runTest(testDispatcher) {
        var rawMalformedBytes: String? = "{corrupt"
        var refuseClears = true
        val backing = FakeTrailDraftRepository()
        val malformedRepo = object : TrailDraftRepository by backing {
            override suspend fun loadDraft(): TrailDraftLoadResult = if (rawMalformedBytes != null) {
                TrailDraftLoadResult.Malformed(IllegalArgumentException("bad json"))
            } else {
                backing.loadDraft()
            }

            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> =
                if (refuseClears) Result.failure(IOException("disk refused")) else backing.saveDraft(draft)

            override suspend fun clearDraft(): Result<Unit> {
                if (refuseClears) return Result.failure(IOException("disk refused"))
                rawMalformedBytes = null
                return backing.clearDraft()
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Summit")
        }
        val vm = createViewModel(draftRepository = malformedRepo, overlayState = overlayState)
        advanceUntilIdle()

        vm.onAction(TrailMakerAction.StartFreshAfterRestoreFailure)
        advanceUntilIdle()
        assertThat(vm.uiState.value.startFreshFailed).isTrue()
        assertThat(vm.uiState.value.restoreFailure).isEqualTo(TrailDraftRestoreFailure.MALFORMED)
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()
        assertThat(vm.uiState.value.isEmpty).isTrue()
        assertThat(rawMalformedBytes).isEqualTo("{corrupt")
        assertThat(backing.saveCount).isEqualTo(0)

        // The destination waited with the editor: a clear that goes through applies it once.
        refuseClears = false
        vm.onAction(TrailMakerAction.StartFreshAfterRestoreFailure)
        advanceUntilIdle()
        assertThat(vm.uiState.value.startFreshFailed).isFalse()
        assertThat(vm.uiState.value.restoreFailure).isNull()
        assertThat(rawMalformedBytes).isNull()
        assertThat(backing.currentStoredDraft.waypoints.map { it.name }).containsExactly("Summit")
    }

    private fun createViewModel(
        draftRepository: TrailDraftRepository,
        overlayState: TrailDraftOverlayState = TrailDraftOverlayState()
    ): TrailMakerViewModel {
        val appScope = CoroutineScope(SupervisorJob() + testDispatcher)
        return TrailMakerViewModel(
            trailDraftRepository = draftRepository,
            hikeRepository = FakeHikeRepository(),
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
            draftWriteCoordinator = TrailDraftWriteCoordinator(appScope),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )
    }
}
