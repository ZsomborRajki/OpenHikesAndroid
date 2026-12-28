package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.data.HikeLinkFailure
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocus
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapRouteHighlight
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.haptics.InteractionHaptic
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HikeLibraryViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun importsValidAndFailingGpxAndReflectsSelectedHikeClaim() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(
            uriString = "content://docs/thumsee.gpx",
            bytes = TestFixtures.thumseeLoopFastGpxBytes(),
            fileName = "thumsee.gpx"
        )
        val coordinator = MapClaimCoordinator()
        val viewModel = HikeLibraryViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = coordinator,
            routeHighlightState = RouteHighlightState(),
            mapFocusGate = MapFocusGate(),
            hikeLinks = FakeHikeLinkRepository(),
            importLandings = GpxImportLandings(),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            assertThat(awaitItem().hikes).isEmpty()

            viewModel.onImportGpxUris(listOf("content://docs/missing.gpx"))
            val importingOrError = awaitItem()
            val failed = if (importingOrError.importError != null) {
                importingOrError
            } else {
                awaitItem()
            }
            assertThat(failed.importError).isEqualTo(GpxImportFailure.UNREADABLE)

            viewModel.onDismissImportError()
            assertThat(awaitItem().importError).isNull()

            viewModel.onImportGpxUris(listOf("content://docs/thumsee.gpx"))
            advanceUntilIdle()
            val latest = expectMostRecentItem()
            assertThat(latest.hikes).hasSize(1)
            val hikeId = latest.hikes.first().id

            coordinator.registerClaim(MapClaim(routeKey = "detail", depth = 1, selectedHikeId = hikeId))
            assertThat(awaitItem().selectedHikeId).isEqualTo(hikeId)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun oneTrackImportReportsThePlacesAndPhotoMarkersItsCapsLeftOutUntilDismissed() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(
            uriString = "content://docs/crowded.gpx",
            bytes = CrowdedTrailFixture.gpxBytes(placeCount = 201, photoMarkerCount = 201),
            fileName = "crowded.gpx"
        )
        repo.registerUriPayload(
            uriString = "content://docs/at-the-caps.gpx",
            bytes = CrowdedTrailFixture.gpxBytes(placeCount = 200, photoMarkerCount = 200),
            fileName = "at-the-caps.gpx"
        )
        val viewModel = HikeLibraryViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            mapFocusGate = MapFocusGate(),
            hikeLinks = FakeHikeLinkRepository(),
            importLandings = GpxImportLandings(),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            assertThat(awaitItem().hikes).isEmpty()

            viewModel.onImportGpxUris(listOf("content://docs/crowded.gpx"))
            advanceUntilIdle()
            val imported = expectMostRecentItem()
            assertThat(imported.trackChoice).isNull()
            assertThat(imported.importReport).isEqualTo(
                GpxImportReport(
                    importedCount = 1,
                    offeredTrackCount = 1,
                    placesPastLimit = 1,
                    photoMarkersPastLimit = 1
                )
            )
            val hike = repo.observeHike(imported.hikes.single().id).first()
            assertThat(hike?.places).hasSize(200)
            assertThat(hike?.photos).hasSize(200)

            viewModel.onDismissImportReport()
            assertThat(awaitItem().importReport).isNull()

            viewModel.onImportGpxUris(listOf("content://docs/at-the-caps.gpx"))
            advanceUntilIdle()
            val atTheCaps = expectMostRecentItem()
            assertThat(atTheCaps.hikes).hasSize(2)
            assertThat(atTheCaps.importReport).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun multiTrackImportAsksWhichTracksKeepsTheTickedAndReportsHowManyBecameHikes() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(
            uriString = "content://docs/three-days.gpx",
            bytes = TestFixtures.thumseeThreeDaysGpxBytes(),
            fileName = "thumsee-three-days.gpx"
        )
        val viewModel = HikeLibraryViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            mapFocusGate = MapFocusGate(),
            hikeLinks = FakeHikeLinkRepository(),
            importLandings = GpxImportLandings(),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            assertThat(awaitItem().hikes).isEmpty()

            viewModel.onImportGpxUris(listOf("content://docs/three-days.gpx"))
            advanceUntilIdle()
            val asking = expectMostRecentItem()
            assertThat(asking.isImporting).isTrue()
            assertThat(asking.hikes).isEmpty()
            val question = requireNotNull(asking.trackChoice).question
            assertThat(question.tracks.map { it.title }).containsExactly(
                TestFixtures.THUMSEE_DAY_ONE_TITLE,
                "thumsee-three-days, Track 2",
                TestFixtures.THUMSEE_DAY_THREE_TITLE
            ).inOrder()

            viewModel.onToggleImportTrack(1)
            viewModel.onConfirmTrackChoice()
            advanceUntilIdle()
            val imported = expectMostRecentItem()
            assertThat(imported.trackChoice).isNull()
            assertThat(imported.isImporting).isFalse()
            assertThat(imported.hikes.map { it.displayTitle })
                .containsExactly(TestFixtures.THUMSEE_DAY_ONE_TITLE, TestFixtures.THUMSEE_DAY_THREE_TITLE)
            // The choice's note already said the file's off-track waypoint stays behind.
            assertThat(imported.importReport).isEqualTo(GpxImportReport(importedCount = 2, offeredTrackCount = 3))

            viewModel.onDismissImportReport()
            assertThat(awaitItem().importReport).isNull()

            viewModel.onImportGpxUris(listOf("content://docs/three-days.gpx"))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().trackChoice).isNotNull()
            viewModel.onCancelTrackChoice()
            advanceUntilIdle()
            val cancelled = expectMostRecentItem()
            assertThat(cancelled.trackChoice).isNull()
            assertThat(cancelled.importReport).isNull()
            assertThat(cancelled.importError).isNull()
            assertThat(cancelled.hikes).hasSize(2)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun rowLinesFitEachSavedHikeCutAtItsPausesAndLeaveTheRecordingDraftOut() = runTest {
        val paused = Hike(
            id = HikeId("paused"),
            title = "Two Pieces",
            distanceMeters = 2_000.0,
            dateEpochMillis = 20_000L,
            route = listOf(
                RouteCoordinate(47.70, 12.80),
                RouteCoordinate(47.71, 12.80),
                RouteCoordinate(47.71, 12.82, boundary = RouteBoundary.PAUSED),
                RouteCoordinate(47.70, 12.82)
            )
        )
        val recording = Hike(
            id = HikeId("recording"),
            title = "Recording",
            distanceMeters = 300.0,
            dateEpochMillis = 30_000L,
            isRecording = true,
            route = listOf(RouteCoordinate(47.60, 12.70), RouteCoordinate(47.61, 12.70))
        )
        val viewModel = createSortViewModel(FakeHikeRepository(listOf(paused, recording)), FakeRecordingController())

        viewModel.rowLines.test {
            assertThat(awaitItem()).isEmpty()
            advanceUntilIdle()
            val lines = expectMostRecentItem()

            assertThat(lines.keys).containsExactly(paused.id)
            val sketch = lines.getValue(paused.id)
            assertThat(sketch.runs).hasSize(2)
            assertThat(sketch.runs.first().last()).isNotEqualTo(sketch.runs.last().first())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun deleteConfirmationClearsHighlightAndInvokesCallbackOnlyOnSuccess() = runTest {
        val sampleHike = Hike(
            id = HikeId("h1"),
            title = "Morning Ridge",
            distanceMeters = 1200.0,
            dateEpochMillis = 10_000L,
            route = listOf(RouteCoordinate(47.7, 12.8), RouteCoordinate(47.71, 12.81))
        )
        val repo = FakeHikeRepository(listOf(sampleHike))
        val highlightState = RouteHighlightState().apply {
            move(MapRouteHighlight(sampleHike.id, GeoCoordinate(47.7, 12.8), "#1B7F3B"))
        }
        val viewModel = HikeLibraryViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = highlightState,
            mapFocusGate = MapFocusGate(),
            hikeLinks = FakeHikeLinkRepository(),
            importLandings = GpxImportLandings(),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            val loaded = awaitItem().let { if (it.hikes.isEmpty()) awaitItem() else it }
            val target = loaded.hikes.single()

            viewModel.onRequestDelete(target)
            assertThat(awaitItem().pendingDeleteHike).isEqualTo(target)
            viewModel.onCancelDelete()
            assertThat(awaitItem().pendingDeleteHike).isNull()

            repo.nextDeleteFailure = IOException("Locked")
            viewModel.onRequestDelete(target)
            awaitItem()
            viewModel.onConfirmDelete()
            advanceUntilIdle()
            val errorState = expectMostRecentItem()
            assertThat(errorState.actionError).isEqualTo(HikeLibraryViewModel.DELETE_ERROR_KEY)
            assertThat(viewModel.deletedHikes.pending.value).isEmpty()

            viewModel.onDismissActionError()
            awaitItem()
            viewModel.onRequestDelete(target)
            awaitItem()
            viewModel.onConfirmDelete()
            advanceUntilIdle()
            val afterDelete = expectMostRecentItem()
            assertThat(afterDelete.hikes).isEmpty()
            assertThat(viewModel.deletedHikes.pending.value).containsExactly(sampleHike.id)
            assertThat(highlightState.highlight.value).isNull()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun pendingLinkRemovalOutlivesTheHikeAndAnOfflineRetry() = runTest {
        val links = FakeHikeLinkRepository()
        val viewModel = batchViewModel(FakeHikeRepository(), MapFocusGate(), GpxImportLandings(), links = links)
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.NONE)
            links.pendingStops.value = true
            assertThat(awaitItem().linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.PENDING)

            links.nextStop = HikeLinkFailure.OFFLINE
            viewModel.onRetryLinkRemoval()
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.PENDING)
            links.nextStop = null
            viewModel.onRetryLinkRemoval()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().linkRemoval).isEqualTo(HikeLibraryUiState.LinkRemoval.NONE)
        }
    }

    @Test
    fun switchesSortsAndValidatesElevationForHilliest() = runTest {
        val (alpha, beta, gamma) = sampleSortTestHikes()
        val repo = FakeHikeRepository(listOf(alpha, beta, gamma))
        val viewModel = createSortViewModel(repo, FakeRecordingController())

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().hikes.map { it.id })
                .containsExactly(gamma.id, beta.id, alpha.id)
                .inOrder()
            assertThat(repo.validateElevationCalls).isEqualTo(0)

            viewModel.onSelectSort(HikeListSort.LONGEST)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().hikes.map { it.id })
                .containsExactly(alpha.id, gamma.id, beta.id)
                .inOrder()

            viewModel.onSelectSort(HikeListSort.HILLIEST)
            advanceUntilIdle()
            assertThat(repo.validateElevationCalls).isGreaterThan(0)
            assertThat(expectMostRecentItem().hikes.map { it.id })
                .containsExactly(beta.id, gamma.id, alpha.id)
                .inOrder()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun onlyAReorderThatWasSavedPlaysTheMove() = runTest {
        val repo = FakeHikeRepository(sampleSortTestHikes().toList())
        val viewModel = createSortViewModel(repo, FakeRecordingController())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        advanceUntilIdle()
        viewModel.moveHaptics.test {
            viewModel.onEnterReorderMode()
            viewModel.onMoveHike(0, -1)
            repo.nextOrderFailure = IOException("Disk locked")
            viewModel.onMoveHike(1, 0)
            advanceUntilIdle()
            expectNoEvents()

            viewModel.onMoveHike(1, 0)
            advanceUntilIdle()
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.MOVED)
            viewModel.onExitReorderMode()
            advanceUntilIdle()
            expectNoEvents()
        }
    }

    @Test
    fun supportsCustomReorderingWithActivePinningAndResetOnSort() = runTest {
        val (alpha, beta, gamma) = sampleSortTestHikes()
        val repo = FakeHikeRepository(listOf(alpha, beta, gamma))
        val recordingController = FakeRecordingController()
        val viewModel = createSortViewModel(repo, recordingController)

        viewModel.uiState.test {
            advanceUntilIdle()
            recordingController.setSessionState(
                RecordingSessionState(sessionId = alpha.id.value, phase = RecordingPhase.RECORDING)
            )
            advanceUntilIdle()
            val pinned = expectMostRecentItem()
            assertThat(pinned.activeHikeId).isEqualTo(alpha.id)
            assertThat(pinned.hikes.map { it.id }).containsExactly(alpha.id, gamma.id, beta.id).inOrder()

            viewModel.onEnterReorderMode()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isReordering).isTrue()

            viewModel.onMoveHike(0, 1)
            advanceUntilIdle()
            expectNoEvents()
            assertThat(viewModel.uiState.value.isCustomOrder).isFalse()

            viewModel.onMoveHike(2, 1)
            advanceUntilIdle()
            val reordered = expectMostRecentItem()
            assertThat(reordered.isCustomOrder).isTrue()
            assertThat(reordered.hikes.map { it.id }).containsExactly(alpha.id, beta.id, gamma.id).inOrder()

            viewModel.onExitReorderMode()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isReordering).isFalse()

            viewModel.onSelectSort(HikeListSort.ALPHABETICAL)
            advanceUntilIdle()
            val sortedAlpha = expectMostRecentItem()
            assertThat(sortedAlpha.isCustomOrder).isFalse()
            assertThat(sortedAlpha.hikes.map { it.id }).containsExactly(alpha.id, beta.id, gamma.id).inOrder()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun selectingSortSerializesBehindInFlightMoveAndAbortsWhenResetFails() = runTest {
        val (alpha, beta, gamma) = sampleSortTestHikes()
        val repo = FakeHikeRepository(listOf(alpha, beta, gamma))
        val settingsRepo = FakeUserSettingsRepository()
        val viewModel = HikeLibraryViewModel(
            hikeRepository = repo,
            userSettingsRepository = settingsRepo,
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            mapFocusGate = MapFocusGate(),
            hikeLinks = FakeHikeLinkRepository(),
            importLandings = GpxImportLandings(),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            expectMostRecentItem()

            // Move while save is suspended, then exit reorder and choose Longest immediately.
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            repo.saveOrderGate = gate
            viewModel.onEnterReorderMode()
            viewModel.onMoveHike(2, 0)
            viewModel.onExitReorderMode()
            viewModel.onSelectSort(HikeListSort.LONGEST)
            advanceUntilIdle()

            gate.complete(Unit)
            repo.saveOrderGate = null
            advanceUntilIdle()
            val afterRace = expectMostRecentItem()
            assertThat(afterRace.isCustomOrder).isFalse()
            assertThat(afterRace.sort).isEqualTo(HikeListSort.LONGEST)
            assertThat(afterRace.hikes.map { it.id }).containsExactly(alpha.id, gamma.id, beta.id).inOrder()

            // Re-enter custom order, fail clearCustomHikeOrder, and verify preference is unchanged.
            viewModel.onMoveHike(2, 0)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isCustomOrder).isTrue()

            repo.nextOrderFailure = IOException("Disk locked")
            viewModel.onSelectSort(HikeListSort.ALPHABETICAL)
            advanceUntilIdle()
            val failedReset = expectMostRecentItem()
            assertThat(failedReset.actionError).isEqualTo(HikeLibraryViewModel.SORT_ERROR_KEY)
            assertThat(failedReset.isCustomOrder).isTrue()
            assertThat(failedReset.sort).isEqualTo(HikeListSort.LONGEST)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aPickedFileHandsItsKeptHikesOnClaimedWhenThePickerAnswered() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload("content://docs/thumsee.gpx", TestFixtures.thumseeLoopFastGpxBytes(), "thumsee.gpx")
        repo.registerUriPayload("content://docs/broken.gpx", "<gpx><trk>".encodeToByteArray(), "broken.gpx")
        val gate = MapFocusGate().apply { observe(MapFocus(screens = listOf("home"))) }
        val landings = GpxImportLandings()
        val viewModel = HikeLibraryViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            mapFocusGate = gate,
            hikeLinks = FakeHikeLinkRepository(),
            importLandings = landings,
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )

        viewModel.onImportGpxUris(listOf("content://docs/thumsee.gpx"))
        advanceUntilIdle()

        val landing = checkNotNull(landings.landings.tryReceive().getOrNull())
        assertThat(landing.hikes.map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        // Nothing happened since the picker answered, so the hike may still take the map.
        assertThat(gate.holds(landing.focus, underWay = null)).isTrue()

        // A file that became no hike has nothing to land.
        viewModel.onImportGpxUris(listOf("content://docs/broken.gpx"))
        advanceUntilIdle()
        assertThat(landings.landings.tryReceive().getOrNull()).isNull()
        // Picking it was still a newer choice than the first file.
        assertThat(gate.holds(landing.focus, underWay = null)).isFalse()
    }

    @Test
    fun severalPickedFilesShowTheirProgressSayOneSummaryAndLandOnce() = runTest {
        val repo = batchRepo()
        val lastFile = CompletableDeferred<Unit>()
        repo.importGatesByUri[CROWDED_URI] = lastFile
        val gate = MapFocusGate().apply { observe(MapFocus(screens = listOf("home"))) }
        val landings = GpxImportLandings()
        val viewModel = batchViewModel(repo, gate, landings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onImportGpxUris(listOf(LOOP_URI, BROKEN_URI, LOOP_URI, CROWDED_URI))
        advanceUntilIdle()

        // The same file picked twice is read once, so this is the third file of three.
        val reading = viewModel.uiState.value
        assertThat(reading.isImporting).isTrue()
        assertThat(reading.importProgress).isEqualTo(GpxImportProgress(position = 3, total = 3))
        assertThat(landings.landings.tryReceive().getOrNull()).isNull()

        lastFile.complete(Unit)
        advanceUntilIdle()

        val done = viewModel.uiState.value
        assertThat(done.isImporting).isFalse()
        assertThat(done.importProgress).isNull()
        // One summary for the lot, not a banner per file.
        assertThat(done.importError).isNull()
        assertThat(done.importReport).isNull()
        val summary = checkNotNull(done.importSummary)
        assertThat(summary.importedHikeCount).isEqualTo(2)
        assertThat(summary.failures.map { it.fileName }).containsExactly("broken.gpx")
        assertThat(summary.leftOut.map { it.fileName }).containsExactly("crowded.gpx")
        assertThat(repo.importedUris).containsExactly(LOOP_URI, BROKEN_URI, CROWDED_URI).inOrder()

        val landing = checkNotNull(landings.landings.tryReceive().getOrNull())
        assertThat(landing.hikes.map { it.displayTitle })
            .containsExactly(CrowdedTrailFixture.TITLE, TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            .inOrder()
        assertThat(gate.holds(landing.focus, underWay = null)).isTrue()
        assertThat(landings.landings.tryReceive().getOrNull()).isNull()

        viewModel.onDismissImportSummary()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.importSummary).isNull()
    }

    @Test
    fun stoppingABatchKeepsTheFilesAlreadyImportedAndSaysTheRestWereNot() = runTest {
        val repo = batchRepo()
        repo.importGatesByUri[CROWDED_URI] = CompletableDeferred()
        val landings = GpxImportLandings()
        val viewModel = batchViewModel(repo, MapFocusGate(), landings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onImportGpxUris(listOf(LOOP_URI, CROWDED_URI, BROKEN_URI))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.importProgress).isEqualTo(GpxImportProgress(position = 2, total = 3))

        // The second file's provider never answers; Stop doesn't wait for it.
        viewModel.onStopImport()
        advanceUntilIdle()

        val stopped = viewModel.uiState.value
        assertThat(stopped.isImporting).isFalse()
        val summary = checkNotNull(stopped.importSummary)
        assertThat(summary.importedHikeCount).isEqualTo(1)
        assertThat(summary.stoppedCount).isEqualTo(2)
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        val landing = checkNotNull(landings.landings.tryReceive().getOrNull())
        assertThat(landing.hikes.map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)

        // A new pick may start straight away.
        viewModel.onImportGpxUris(listOf(BROKEN_URI))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.importError).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(viewModel.uiState.value.importSummary).isNull()
    }

    @Test
    fun aBatchTheSystemEndedTheAppInSaysWhatItKeptAndWhatItNeverRead() = runTest {
        val repo = batchRepo()
        repo.importGatesByUri[CROWDED_URI] = CompletableDeferred()
        val savedState = SavedStateHandle()
        val viewModel = batchViewModel(repo, MapFocusGate(), GpxImportLandings(), savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onImportGpxUris(listOf(LOOP_URI, CROWDED_URI, BROKEN_URI))
        advanceUntilIdle()

        // The system ends the app while the second file is read; the batch is not resumed.
        val restored = batchViewModel(
            batchRepo(),
            MapFocusGate(),
            GpxImportLandings(),
            SavedStateHandle(savedState.keys().associateWith { savedState.get<Any>(it) })
        )
        val summary = checkNotNull(restored.uiState.first { it.importSummary != null }.importSummary)
        assertThat(summary.importedHikeCount).isEqualTo(1)
        assertThat(summary.stoppedCount).isEqualTo(2)
        assertThat(restored.uiState.value.isImporting).isFalse()

        // A batch that ends normally leaves nothing to say after a later restore.
        viewModel.onStopImport()
        advanceUntilIdle()
        assertThat(savedState.keys()).isEmpty()
    }

    @Test
    fun aStopThatLandsWhileAFileIsBeingWrittenCountsThatFileAsImported() = runTest {
        val repo = batchRepo()
        val write = CompletableDeferred<Unit>()
        repo.commitHold = write
        val landings = GpxImportLandings()
        val viewModel = batchViewModel(repo, MapFocusGate(), landings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onImportGpxUris(listOf(LOOP_URI, CROWDED_URI))
        advanceUntilIdle()
        viewModel.onStopImport()
        advanceUntilIdle()
        // The first file's hike is being written: Stop waits for it rather than drop it unsaid.
        assertThat(viewModel.uiState.value.isImporting).isTrue()

        repo.commitHold = null
        write.complete(Unit)
        advanceUntilIdle()

        val summary = checkNotNull(viewModel.uiState.value.importSummary)
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(summary.importedHikeCount).isEqualTo(1)
        assertThat(summary.stoppedCount).isEqualTo(1)
        assertThat(repo.importedUris).containsExactly(LOOP_URI)
        val landing = checkNotNull(landings.landings.tryReceive().getOrNull())
        assertThat(landing.hikes.map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
    }

    private fun batchRepo() = FakeHikeRepository().apply {
        registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "thumsee.gpx")
        registerUriPayload(BROKEN_URI, "<gpx><trk>".encodeToByteArray(), "broken.gpx")
        registerUriPayload(
            CROWDED_URI,
            CrowdedTrailFixture.gpxBytes(placeCount = 201, photoMarkerCount = 0),
            "crowded.gpx"
        )
    }

    private fun batchViewModel(
        repo: FakeHikeRepository,
        gate: MapFocusGate,
        landings: GpxImportLandings,
        savedState: SavedStateHandle = SavedStateHandle(),
        links: FakeHikeLinkRepository = FakeHikeLinkRepository()
    ) = HikeLibraryViewModel(
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        mapFocusGate = gate,
        hikeLinks = links,
        importLandings = landings,
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        savedState = savedState
    )

    private fun createSortViewModel(
        repo: FakeHikeRepository,
        recordingController: FakeRecordingController
    ): HikeLibraryViewModel = HikeLibraryViewModel(
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = recordingController,
        trailWalkController = FakeTrailWalkController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        mapFocusGate = MapFocusGate(),
        hikeLinks = FakeHikeLinkRepository(),
        importLandings = GpxImportLandings(),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        savedState = SavedStateHandle()
    )

    private fun sampleSortTestHikes(): Triple<Hike, Hike, Hike> = Triple(
        Hike(
            id = HikeId("alpha"),
            title = "Alpha Flat",
            distanceMeters = 8_000.0,
            dateEpochMillis = 10_000L,
            route = listOf(
                RouteCoordinate(47.70, 12.80, elevationMeters = 500.0),
                RouteCoordinate(47.71, 12.81, elevationMeters = 510.0)
            )
        ),
        Hike(
            id = HikeId("beta"),
            title = "Beta Steep",
            distanceMeters = 3_000.0,
            dateEpochMillis = 20_000L,
            route = listOf(
                RouteCoordinate(47.72, 12.82, elevationMeters = 500.0),
                RouteCoordinate(47.73, 12.83, elevationMeters = 1_100.0)
            )
        ),
        Hike(
            id = HikeId("gamma"),
            title = "Gamma Newest",
            distanceMeters = 5_000.0,
            dateEpochMillis = 30_000L,
            route = listOf(
                RouteCoordinate(47.74, 12.84, elevationMeters = 600.0),
                RouteCoordinate(47.75, 12.85, elevationMeters = 750.0)
            )
        )
    )

    private companion object {
        const val LOOP_URI = "content://docs/thumsee.gpx"
        const val BROKEN_URI = "content://docs/broken.gpx"
        const val CROWDED_URI = "content://docs/crowded.gpx"
    }
}
