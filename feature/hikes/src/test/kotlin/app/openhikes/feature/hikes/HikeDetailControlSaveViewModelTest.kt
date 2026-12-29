package app.openhikes.feature.hikes

import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteTableLockedException
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The hike sheet's Follow This Trail and place Pins switches must agree with the stored choice
 * after a slow or superseded write and offer a retry when saving fails.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeDetailControlSaveViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
        )
    )
    private val repo = FakeHikeRepository(listOf(hike))
    private val settings = FakeUserSettingsRepository()
    private val walkController = FakeTrailWalkController(autoFollowStore = repo)

    @Test
    fun restoredFollowIgnoresAnOldWriteAndItsLateSuccess() = runTest {
        restoreDuringFollowSave(succeeds = true)
    }

    @Test
    fun restoredFollowIgnoresAnOldWriteAndItsLateFailure() = runTest {
        restoreDuringFollowSave(succeeds = false)
    }

    private suspend fun TestScope.restoreDuringFollowSave(succeeds: Boolean) {
        val library = RestorableLibrary()
        val walk = FakeTrailWalkController(autoFollowStore = library)
        val detail = createViewModel(hikeRepository = library, trailWalkController = walk)
        detail.uiState.test {
            advanceUntilIdle()
            val reply = CompletableDeferred<Unit>()
            library.holdReply = reply
            if (!succeeds) repo.nextAutoFollowFailure = IOException("Disk full")
            detail.setFollow(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().followSwitchShows()).isFalse()
            assertThat(library.attempts).containsExactly(1L to false)

            library.restore()
            advanceUntilIdle()
            val restored = expectMostRecentItem()
            assertThat(restored.hikeGeneration).isEqualTo(2L)
            assertThat(restored.followSwitchShows()).isTrue()
            assertThat(restored.failedControlSaves).isEmpty()

            reply.complete(Unit)
            advanceUntilIdle()
            assertThat(detail.uiState.value.followSwitchShows()).isTrue()
            assertThat(detail.uiState.value.failedControlSaves).isEmpty()
            detail.setFollow(!detail.uiState.value.followSwitchShows())
            advanceUntilIdle()
            assertThat(library.attempts).containsExactly(1L to false, 2L to false).inOrder()
            assertThat(expectMostRecentItem().hike?.autoFollowEnabled).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun lateSuccessCannotHideTheRestoredHikesOwnFailureOrChangeItsRetry() = runTest {
        val library = RestorableLibrary()
        val walk = FakeTrailWalkController(autoFollowStore = library)
        val detail = createViewModel(hikeRepository = library, trailWalkController = walk)
        detail.uiState.test {
            advanceUntilIdle()
            val oldReply = CompletableDeferred<Unit>()
            library.holdReply = oldReply
            detail.setFollow(false)
            advanceUntilIdle()
            library.restore()
            advanceUntilIdle()
            val restored = expectMostRecentItem()
            assertThat(restored.followSwitchShows()).isTrue()
            assertThat(restored.failedControlSaves).isEmpty()

            library.holdReply = null
            repo.nextAutoFollowFailure = IOException("Disk full")
            detail.setFollow(!restored.followSwitchShows())
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedControlSaves.keys).containsExactly(HikeControl.FOLLOW_TRAIL)
            oldReply.complete(Unit)
            advanceUntilIdle()
            assertThat(detail.uiState.value.followSwitchShows()).isTrue()
            assertThat(detail.uiState.value.failedControlSaves.keys).containsExactly(HikeControl.FOLLOW_TRAIL)

            detail.onControlSaveAction(detail.uiState.value.controlSaveAction(HikeControlSaveButton.RETRY))
            advanceUntilIdle()
            assertThat(library.attempts).containsExactly(1L to false, 2L to false, 2L to false).inOrder()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()
            assertThat(detail.uiState.value.followSwitchShows()).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun oldBannerCannotRetryTheRestoredHikesFailureOrNewPinsFailure() = runTest {
        staleBannerAfterRestore(HikeControlSaveButton.RETRY)
    }

    @Test
    fun oldBannerCannotDismissTheRestoredHikesFailureOrNewPinsFailure() = runTest {
        staleBannerAfterRestore(HikeControlSaveButton.DISMISS)
    }

    private suspend fun TestScope.staleBannerAfterRestore(action: HikeControlSaveButton) {
        val library = RestorableLibrary()
        val walk = FakeTrailWalkController(autoFollowStore = library)
        val detail = createViewModel(hikeRepository = library, trailWalkController = walk)
        detail.uiState.test {
            advanceUntilIdle()
            repo.nextAutoFollowFailure = IOException("Disk full")
            detail.setFollow(false)
            advanceUntilIdle()
            val old = expectMostRecentItem()
            assertThat(old.failedControlSaves.keys).containsExactly(HikeControl.FOLLOW_TRAIL)
            val oldClick = { detail.onControlSaveAction(old.controlSaveAction(action)) }

            library.restore()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().hikeGeneration).isEqualTo(2L)
            repo.nextAutoFollowFailure = IOException("Disk full")
            settings.nextWriteFailure = IOException("Disk full")
            detail.setFollow(false)
            detail.onSetShowPlacePins(false)
            advanceUntilIdle()
            val current = expectMostRecentItem()
            assertThat(current.failedControlSaves.keys)
                .containsExactly(HikeControl.FOLLOW_TRAIL, HikeControl.PLACE_PINS)

            oldClick()
            advanceUntilIdle()
            assertThat(library.attempts).containsExactly(1L to false, 2L to false).inOrder()
            assertThat(settings.currentSettings.showsPlacePins).isTrue()
            assertThat(detail.uiState.value.failedControlSaves).isEqualTo(current.failedControlSaves)

            detail.onControlSaveAction(current.controlSaveAction(action))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()
            val dismissed = action == HikeControlSaveButton.DISMISS
            assertThat(detail.uiState.value.followSwitchShows()).isEqualTo(dismissed)
            assertThat(settings.currentSettings.showsPlacePins).isEqualTo(dismissed)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun restoreForgetsOnlyTheOldFollowFailureAndRetryStillSavesPins() = runTest {
        val library = RestorableLibrary()
        val walk = FakeTrailWalkController(autoFollowStore = library)
        val detail = createViewModel(hikeRepository = library, trailWalkController = walk)
        detail.uiState.test {
            advanceUntilIdle()
            repo.nextAutoFollowFailure = IOException("Disk full")
            settings.nextWriteFailure = IOException("Disk full")
            detail.setFollow(false)
            detail.onSetShowPlacePins(false)
            advanceUntilIdle()
            val beforeRestore = expectMostRecentItem()
            assertThat(beforeRestore.failedControlSaves.keys)
                .containsExactly(HikeControl.FOLLOW_TRAIL, HikeControl.PLACE_PINS)

            library.restore()
            advanceUntilIdle()
            val restored = expectMostRecentItem()
            assertThat(restored.followSwitchShows()).isTrue()
            assertThat(restored.failedControlSaves.keys).containsExactly(HikeControl.PLACE_PINS)
            detail.onControlSaveAction(beforeRestore.controlSaveAction(HikeControlSaveButton.RETRY))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()
            assertThat(settings.currentSettings.showsPlacePins).isFalse()
            assertThat(library.attempts).containsExactly(1L to false)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun completedSaveAndQueuedReadsCannotOverrideTheRestoredSwitchOrItsFirstTap() = runTest {
        val library = RestorableLibrary()
        val walk = FakeTrailWalkController(autoFollowStore = library)
        val deliverOldOff = CompletableDeferred<Unit>()
        val tap = CompletableDeferred<Unit>()
        val readBack = CompletableDeferred<Unit>()
        var reads = 0
        lateinit var detail: HikeDetailViewModel
        val delayed = object : HikeRepository by library {
            override fun observeHike(hikeId: HikeId) = flow {
                val snapshot = repo.observeHike(hikeId).first()
                when (++reads) {
                    2 -> deliverOldOff.await()
                    3 -> {
                        emit(snapshot)
                        tap.await()
                        // The save runs inline. Deliver the queued On before cancellation reaches this read.
                        detail.setFollow(!detail.uiState.value.followSwitchShows())
                    }
                    4 -> readBack.await()
                }
                emit(snapshot)
            }
        }
        detail = createViewModel(
            hikeRepository = delayed,
            trailWalkController = walk,
            applicationScope = TestScope(UnconfinedTestDispatcher(testScheduler))
        )
        detail.uiState.test {
            advanceUntilIdle()
            detail.setFollow(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().followSwitchShows()).isFalse()
            library.restore()
            deliverOldOff.complete(Unit)
            advanceUntilIdle()
            val restored = expectMostRecentItem()
            assertThat(restored.hikeGeneration).isEqualTo(2L)
            assertThat(restored.followSwitchShows()).isTrue()
            assertThat(restored.failedControlSaves).isEmpty()

            tap.complete(Unit)
            advanceUntilIdle()
            assertThat(reads).isEqualTo(4)
            assertThat(library.attempts).containsExactly(1L to false, 2L to false).inOrder()
            assertThat(detail.uiState.value.followSwitchShows()).isFalse()
            assertThat(detail.uiState.value.failedControlSaves).isEmpty()
            readBack.complete(Unit)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().hike?.autoFollowEnabled).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private inner class RestorableLibrary : HikeRepository by repo {
        private var generation = 1L
        val attempts = mutableListOf<Pair<Long?, Boolean>>()
        var holdReply: CompletableDeferred<Unit>? = null

        override fun hikeGeneration(hikeId: HikeId) = generation

        fun restore() {
            generation++
            repo.restoreHikeForTest(hike.copy(customName = "Restored"))
        }

        override suspend fun setAutoFollowEnabled(
            hikeId: HikeId,
            enabled: Boolean,
            expectedGeneration: Long?
        ): Result<Unit> {
            attempts += expectedGeneration to enabled
            val result = repo.setAutoFollowEnabled(hikeId, enabled)
            holdReply?.await()
            return result
        }
    }

    @Test
    fun followThatFailsToSaveLeavesTheSwitchAndTheRunningWalkAloneAndCanBeRetried() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            startWalk(viewModel)
            repo.nextAutoFollowFailure = IOException("Disk full")

            viewModel.setFollow(false)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.hike?.autoFollowEnabled).isTrue()
            assertThat(failed.followSwitchShows()).isTrue()
            assertThat(walkController.autoFollowChanges).isEmpty()
            assertThat(failed.walkSession.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
            assertThat(failed.failedControlSaves.keys).containsExactly(HikeControl.FOLLOW_TRAIL)

            viewModel.onControlSaveAction(failed.controlSaveAction(HikeControlSaveButton.RETRY))
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.hike?.autoFollowEnabled).isFalse()
            assertThat(retried.followSwitchShows()).isFalse()
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false)
            assertThat(retried.failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aStorageErrorThrownWhileSavingFollowIsShownInsteadOfEscaping() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            repo.nextAutoFollowException = IllegalStateException("database is locked")

            viewModel.setFollow(false)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.hike?.autoFollowEnabled).isTrue()
            assertThat(failed.failedControlSaves.keys).containsExactly(HikeControl.FOLLOW_TRAIL)
            assertThat(walkController.autoFollowChanges).isEmpty()

            viewModel.onControlSaveAction(failed.controlSaveAction(HikeControlSaveButton.DISMISS))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aHikeDeletedWhileFollowSavesNeitherTouchesTheEngineNorAsksToRetry() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate

            viewModel.setFollow(false)
            advanceUntilIdle()
            assertThat(repo.deleteHike(hike.id).isSuccess).isTrue()
            gate.complete(Unit)
            advanceUntilIdle()

            assertThat(walkController.autoFollowChanges).isEmpty()
            assertThat(expectMostRecentItem().failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun twoQuickFollowChangesEndOnTheLatestInTheStoreTheEngineAndTheSwitch() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate

            viewModel.setFollow(false)
            advanceUntilIdle()
            // The switch moves under the finger while the write runs; the store and engine wait for it.
            val saving = expectMostRecentItem()
            assertThat(saving.followSwitchShows()).isFalse()
            assertThat(saving.hike?.autoFollowEnabled).isTrue()
            assertThat(walkController.autoFollowChanges).isEmpty()
            // The second tap asks for the opposite of what the switch now shows.
            viewModel.setFollow(!saving.followSwitchShows())
            gate.complete(Unit)
            advanceUntilIdle()

            val settled = expectMostRecentItem()
            assertThat(settled.hike?.autoFollowEnabled).isTrue()
            assertThat(settled.followSwitchShows()).isTrue()
            assertThat(settled.shownControlValues).containsEntry(HikeControl.FOLLOW_TRAIL, true)
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false, hike.id to true).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFailedHikeReadKeepsTheLastSnapshotAndResumesWithoutAnotherTap() = runTest {
        val failRead = CompletableDeferred<Unit>()
        var attempts = 0
        val viewModel = createViewModel(
            hikeRepository = object : HikeRepository by repo {
                override fun observeHike(hikeId: HikeId) = flow {
                    when (++attempts) {
                        1 -> throw IOException("Unavailable at open")
                        2 -> throw SQLiteDatabaseLockedException()
                        3 -> throw SQLiteTableLockedException()
                        4 -> {
                            emit(hike)
                            failRead.await()
                            throw SQLiteDiskIOException("Interrupted after loading")
                        }
                        else -> emitAll(repo.observeHike(hikeId))
                    }
                }
            }
        )
        viewModel.uiState.test {
            runCurrent()
            assertThat(viewModel.uiState.value.isLoaded).isFalse()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().hike).isEqualTo(hike)

            failRead.complete(Unit)
            runCurrent()
            assertThat(viewModel.uiState.value.hike).isEqualTo(hike)
            repo.setAutoFollowEnabled(hike.id, false).getOrThrow()
            advanceUntilIdle()
            val recovered = expectMostRecentItem()
            assertThat(recovered.hike?.autoFollowEnabled).isFalse()
            assertThat(recovered.followSwitchShows()).isFalse()
            assertThat(attempts).isEqualTo(5)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun markerUsesTheSavedChoiceWhileTheLatestReadIsStillWaiting() = runTest {
        val readBack = CompletableDeferred<Unit>()
        var reads = 0
        lateinit var detail: HikeDetailViewModel
        detail = createViewModel(
            applicationScope = TestScope(UnconfinedTestDispatcher(testScheduler)),
            hikeRepository = object : HikeRepository by repo {
                override fun observeHike(hikeId: HikeId) = flow {
                    when (++reads) {
                        2 -> {
                            val off = repo.observeHike(hikeId).first()
                            // Save On inline, then deliver the queued Off before the reader is cancelled.
                            detail.setFollow(true)
                            emit(off)
                        }
                        else -> {
                            if (reads > 2) readBack.await()
                            emit(repo.observeHike(hikeId).first())
                        }
                    }
                }
            }
        )
        detail.uiState.test {
            advanceUntilIdle()
            detail.setFollow(false)
            advanceUntilIdle()
            assertThat(reads).isEqualTo(3)
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false, hike.id to true).inOrder()
            assertThat(expectMostRecentItem().followSwitchShows()).isTrue()
            walkController.setProgress(
                TrailWalkProgressState(
                    followMarkerHikeId = hike.id,
                    followMarkerRouteRevision = TrailWalkRecord.routeRevision(hike.route),
                    followMarkerDistanceMeters = 55.0
                )
            )
            advanceUntilIdle()
            assertThat(detail.scrubDistanceMeters.value).isEqualTo(55.0)
            readBack.complete(Unit)
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aDelayedOffReadCannotUndoFollowAfterItHasBeenTurnedBackOn() = runTest {
        val reads = HeldReads<Hike?>()
        val viewModel = createViewModel(
            hikeRepository = object : HikeRepository by repo {
                override fun observeHike(hikeId: HikeId): Flow<Hike?> = reads.of { repo.observeHike(hikeId).first() }
            }
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().followSwitchShows()).isTrue()
            viewModel.setFollow(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().followSwitchShows()).isFalse()
            assertThat(reads.openCount).isEqualTo(1)
            val deliverOff = reads.capture()

            viewModel.setFollow(true)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().followSwitchShows()).isTrue()
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false, hike.id to true).inOrder()

            assertThat(reads.openCount).isEqualTo(1)
            deliverOff()
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.followSwitchShows()).isTrue()

            // A genuine change from another screen must still reach this one.
            repo.setAutoFollowEnabled(hike.id, false)
            reads.catchUp(reversed = false) { advanceUntilIdle() }
            assertThat(viewModel.uiState.value.followSwitchShows()).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun savedSwitchesShowAChangeStoredElsewhereWhileTheSheetIsOpen() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            viewModel.setFollow(false)
            viewModel.onSetShowPlacePins(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().followSwitchShows()).isFalse()
            assertThat(viewModel.uiState.value.showsPlacePins).isFalse()

            // Follow turned back on from the hike's other sheet, and Pins from Map Modes.
            assertThat(repo.setAutoFollowEnabled(hike.id, true).isSuccess).isTrue()
            settings.setShowsPlacePins(true)
            advanceUntilIdle()

            val changed = expectMostRecentItem()
            assertThat(changed.followSwitchShows()).isTrue()
            assertThat(changed.showsPlacePins).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFollowChangeQueuedWhenTheSheetClosesIsStillTheOneThatIsStored() = runTest {
        val viewModel = createViewModel()
        val store = ViewModelStore().apply { put("detail", viewModel) }
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate
            viewModel.setFollow(false)
            advanceUntilIdle()
            viewModel.setFollow(true)
            cancelAndIgnoreRemainingEvents()
            store.clear()
            gate.complete(Unit)
            advanceUntilIdle()
        }

        assertThat(repo.observeHike(hike.id).first()?.autoFollowEnabled).isTrue()
        assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false, hike.id to true).inOrder()
    }

    @Test
    fun aLateFailureOfAnOvertakenFollowChangeRaisesNoError() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate
            repo.nextAutoFollowFailure = IOException("Disk full")

            viewModel.setFollow(false)
            advanceUntilIdle()
            viewModel.setFollow(true)
            gate.complete(Unit)
            advanceUntilIdle()

            val settled = expectMostRecentItem()
            assertThat(settled.failedControlSaves).isEmpty()
            assertThat(settled.hike?.autoFollowEnabled).isTrue()
            assertThat(walkController.autoFollowChanges).containsExactly(hike.id to true)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFollowWriteUnderWayWhenTheSheetClosesStillReachesTheEngine() = runTest {
        val viewModel = createViewModel()
        val store = ViewModelStore().apply { put("detail", viewModel) }
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            repo.autoFollowGate = gate
            viewModel.setFollow(false)
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
            store.clear()
            gate.complete(Unit)
            advanceUntilIdle()
        }

        assertThat(repo.observeHike(hike.id).first()?.autoFollowEnabled).isFalse()
        assertThat(walkController.autoFollowChanges).containsExactly(hike.id to false)
    }

    @Test
    fun pinsThatFailToSaveKeepTheMapPinsAndCanBeRetried() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            settings.nextWriteFailure = IOException("Disk full")

            viewModel.onSetShowPlacePins(false)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.showsPlacePins).isTrue()
            assertThat(settings.currentSettings.showsPlacePins).isTrue()
            assertThat(failed.failedControlSaves.keys).containsExactly(HikeControl.PLACE_PINS)

            viewModel.onControlSaveAction(failed.controlSaveAction(HikeControlSaveButton.RETRY))
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.showsPlacePins).isFalse()
            assertThat(retried.failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aNewerPinsChoiceWaitingBehindAFailingOneIsTheOneThatCounts() = runTest {
        val viewModel = createViewModel()
        viewModel.uiState.test {
            advanceUntilIdle()
            val gate = CompletableDeferred<Unit>()
            settings.placePinsGate = gate
            settings.nextWriteFailure = IOException("Disk full")

            viewModel.onSetShowPlacePins(false)
            advanceUntilIdle()
            viewModel.onSetShowPlacePins(true)
            viewModel.onSetShowPlacePins(false)
            gate.complete(Unit)
            advanceUntilIdle()

            val settled = expectMostRecentItem()
            assertThat(settled.showsPlacePins).isFalse()
            assertThat(settings.currentSettings.showsPlacePins).isFalse()
            assertThat(settled.failedControlSaves).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun followSwitchKeepsTheAskedForValueWhileTheSheetsReadsOfTheHikeCatchUpInTheOrderTheyOpened() = runTest {
        followSwitchKeepsTheAskedForValueWhileReadsCatchUp(reversed = false)
    }

    @Test
    fun followSwitchKeepsTheAskedForValueWhileTheSheetsReadsOfTheHikeCatchUpInTheReverseOrder() = runTest {
        followSwitchKeepsTheAskedForValueWhileReadsCatchUp(reversed = true)
    }

    @Test
    fun pinsSwitchKeepsTheAskedForValueWhileTheSheetsReadsOfTheSettingsCatchUpInTheOrderTheyOpened() = runTest {
        pinsSwitchKeepsTheAskedForValueWhileReadsCatchUp(reversed = false)
    }

    @Test
    fun pinsSwitchKeepsTheAskedForValueWhileTheSheetsReadsOfTheSettingsCatchUpInTheReverseOrder() = runTest {
        pinsSwitchKeepsTheAskedForValueWhileReadsCatchUp(reversed = true)
    }

    /**
     * Turns Follow on, then lets each of the sheet's reads of the hike hear of the save one at a
     * time: whichever hears first, the switch never shows Follow off again.
     */
    private suspend fun TestScope.followSwitchKeepsTheAskedForValueWhileReadsCatchUp(reversed: Boolean) {
        val reads = HeldReads<Hike?>()
        val library = FakeHikeRepository(listOf(hike.copy(autoFollowEnabled = false)))
        val viewModel = createViewModel(
            hikeRepository = object : HikeRepository by library {
                override fun observeHike(hikeId: HikeId): Flow<Hike?> = reads.of { library.observeHike(hikeId).first() }
            },
            trailWalkController = FakeTrailWalkController(autoFollowStore = library)
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.followSwitchShows()).isFalse()

            viewModel.setFollow(true)
            advanceUntilIdle()
            assertThat(library.observeHike(hike.id).first()?.autoFollowEnabled).isTrue()
            assertThat(viewModel.uiState.value.followSwitchShows()).isTrue()

            reads.catchUp(reversed) {
                advanceUntilIdle()
                assertThat(viewModel.uiState.value.followSwitchShows()).isTrue()
            }
            assertThat(viewModel.uiState.value.hike?.autoFollowEnabled).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** The place Pins switch, whose reads are of the settings rather than the hike. */
    private suspend fun TestScope.pinsSwitchKeepsTheAskedForValueWhileReadsCatchUp(reversed: Boolean) {
        val reads = HeldReads<UserSettings>()
        val stored = FakeUserSettingsRepository()
        val viewModel = createViewModel(
            userSettingsRepository = object : UserSettingsRepository by stored {
                override val userSettings: Flow<UserSettings> = reads.of { stored.currentSettings }
            }
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.showsPlacePins).isTrue()

            viewModel.onSetShowPlacePins(false)
            advanceUntilIdle()
            assertThat(stored.currentSettings.showsPlacePins).isFalse()
            assertThat(viewModel.uiState.value.showsPlacePins).isFalse()

            reads.catchUp(reversed) {
                advanceUntilIdle()
                assertThat(viewModel.uiState.value.showsPlacePins).isFalse()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun HikeDetailViewModel.setFollow(enabled: Boolean) {
        onWalkAction(HikeWalkAction.SetAutoFollow(enabled, uiState.value.hikeGeneration)) { _, _ -> }
    }

    private fun HikeDetailUiState.followSwitchShows(): Boolean = isFollowTrailShownOn

    private fun TestScope.startWalk(viewModel: HikeDetailViewModel) {
        advanceUntilIdle()
        viewModel.onWalkAction(viewModel.uiState.value.walkToggle) { _, _ -> }
        advanceUntilIdle()
    }

    private fun createViewModel(
        hikeRepository: HikeRepository = repo,
        userSettingsRepository: UserSettingsRepository = settings,
        trailWalkController: FakeTrailWalkController = walkController,
        applicationScope: CoroutineScope = TestScope(mainDispatcherRule.testDispatcher)
    ): HikeDetailViewModel = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = hikeRepository,
        userSettingsRepository = userSettingsRepository,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = trailWalkController,
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(isAvailable = false),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = applicationScope,
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )
}

/**
 * Reads of a store that each hear of a change only when the test passes it on, so a test decides
 * which of a screen's reads learns of a save first.
 */
private class HeldReads<T> {
    private class Read<T>(val copy: MutableStateFlow<T>, val latest: suspend () -> T)

    private val open = CopyOnWriteArrayList<Read<T>>()

    val openCount: Int get() = open.size

    /** A read that starts with what [latest] says now and moves on only in [catchUp]. */
    fun of(latest: suspend () -> T): Flow<T> = flow {
        val read = Read(MutableStateFlow(latest()), latest)
        open += read
        try {
            emitAll(read.copy)
        } finally {
            open -= read
        }
    }

    /** Take a snapshot now, but let the test deliver it after another write has completed. */
    suspend fun capture(): () -> Unit {
        val snapshots = open.map { it.copy to it.latest() }
        return { snapshots.forEach { (copy, value) -> copy.value = value } }
    }

    /** Brings each open read up to date, one at a time in the order they opened or the reverse. */
    suspend fun catchUp(reversed: Boolean, afterEach: () -> Unit) {
        val reads = open.toList().let { if (reversed) it.asReversed() else it }
        for (read in reads) {
            read.copy.value = read.latest()
            afterEach()
        }
    }
}
