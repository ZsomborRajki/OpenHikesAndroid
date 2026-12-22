package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test

/** One file handed over on its own: as the app starts, while it is slow, stopped, and when it fails. */
@OptIn(ExperimentalCoroutinesApi::class)
class IncomingSingleGpxFileTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aProviderThatNeverAnswersIsShownAndStopLetsTheNextFileInAtOnce() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        val answer = CompletableDeferred<Unit>()
        val viewModel = incomingViewModel(DeafProviderRepository(repo, CROWDED_URI, answer))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        viewModel.onIncomingGpx(LOOP_URI)
        advanceTimeBy(SLOW_FILE_MILLIS)
        assertThat(viewModel.uiState.value.importProgress).isNull()
        runCurrent()
        val notice = checkNotNull(viewModel.uiState.value.importProgress)
        assertThat(notice.progress).isEqualTo(GpxImportProgress(position = 1, total = 1))
        assertThat(repo.importedUris).isEmpty()

        viewModel.onStopImport(notice.token)
        runCurrent()

        assertThat(viewModel.uiState.value.importProgress).isNull()
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(checkNotNull(viewModel.uiState.value.hikeToOpen).hikeId)
            .isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))
        // The hiker stopped the file: that is no failure to explain.
        assertThat(viewModel.uiState.value.failure).isNull()

        // The provider answers after all: its hike stays out, and nothing is said of it.
        answer.complete(Unit)
        advanceUntilIdle()
        assertThat(repo.importedUris).containsExactly(LOOP_URI, CROWDED_URI).inOrder()
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(viewModel.uiState.value.landedNotice).isNull()
        assertThat(viewModel.uiState.value.failure).isNull()
    }

    @Test
    fun aSecondTapOnStopNeverStopsTheFileAfterIt() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        repo.importGatesByUri[CROWDED_URI] = CompletableDeferred()
        val loop = CompletableDeferred<Unit>().also { repo.importGatesByUri[LOOP_URI] = it }
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        viewModel.onIncomingGpx(LOOP_URI)
        advanceTimeBy(SLOW_FILE_MILLIS + 1)
        val tapped = checkNotNull(viewModel.uiState.value.importProgress).token
        viewModel.onStopImport(tapped)
        runCurrent()
        assertThat(repo.importedUris).containsExactly(CROWDED_URI, LOOP_URI).inOrder()

        // The next file is being read, and nothing on screen offers to stop it yet.
        viewModel.onStopImport(tapped)
        loop.complete(Unit)
        advanceUntilIdle()
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
    }

    @Test
    fun aSecondTapOnStopNeverStopsTheShareAfterItEither() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(BROKEN_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Again.gpx")
        repo.importGatesByUri[CROWDED_URI] = CompletableDeferred()
        val share = CompletableDeferred<Unit>().also { repo.importGatesByUri[LOOP_URI] = it }
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        viewModel.onIncomingGpxFiles(listOf(LOOP_URI, BROKEN_URI))
        advanceTimeBy(SLOW_FILE_MILLIS + 1)
        val tapped = checkNotNull(viewModel.uiState.value.importProgress).token
        viewModel.onStopImport(tapped)
        runCurrent()

        // Several files show their notice at once, maybe before the first one's is off the screen.
        assertThat(checkNotNull(viewModel.uiState.value.importProgress).progress.total).isEqualTo(2)
        viewModel.onStopImport(tapped)
        share.complete(Unit)
        advanceUntilIdle()
        assertThat(repo.hikes.first()).hasSize(2)
        assertThat(viewModel.uiState.value.importSummary).isNull()
    }

    @Test
    fun aFileReadWithinAMomentNeverShowsTheNotice() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val viewModel = incomingViewModel(repo)
        val shown = mutableListOf<IncomingImportProgress?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect { shown += it.importProgress }
        }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceTimeBy(SLOW_FILE_MILLIS - 1)
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hikeToOpen).isNotNull()
        assertThat(shown.filterNotNull()).isEmpty()
    }

    @Test
    fun theTimeTheHikerTakesToChooseTracksNeverCountsAsASlowFile() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(THREE_DAYS_URI, TestFixtures.thumseeThreeDaysGpxBytes(), "Three Days.gpx")
        val viewModel = incomingViewModel(repo)
        val shown = mutableListOf<IncomingImportProgress?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect { shown += it.importProgress }
        }

        viewModel.onIncomingGpx(THREE_DAYS_URI)
        advanceTimeBy(SLOW_FILE_MILLIS * 10)
        checkNotNull(viewModel.uiState.value.trackChoice)
        viewModel.onConfirmTrackChoice()
        advanceUntilIdle()

        assertThat(repo.hikes.first()).hasSize(3)
        assertThat(shown.filterNotNull()).isEmpty()
    }

    @Test
    fun aStopAsTheHikeIsWrittenKeepsItRatherThanLosingTrackOfIt() = runTest {
        val repo = FakeHikeRepository().apply { commitHold = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceTimeBy(SLOW_FILE_MILLIS + 1)
        viewModel.onStopImport(checkNotNull(viewModel.uiState.value.importProgress).token)
        checkNotNull(repo.commitHold).complete(Unit)
        advanceUntilIdle()

        assertThat(checkNotNull(viewModel.uiState.value.hikeToOpen).hikeId)
            .isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))
        assertThat(viewModel.uiState.value.importProgress).isNull()
    }

    @Test
    fun filesThatFailOneAfterTheOtherAreEachSaidUntilDismissedEvenAfterTheSystemEndsTheApp() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(BROKEN_URI, "<gpx><trk>".encodeToByteArray(), "Broken.gpx")
        val savedState = SavedStateHandle()
        val before = incomingViewModel(repo, savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { before.uiState.collect {} }

        before.onIncomingGpx(BROKEN_URI)
        before.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        val first = checkNotNull(before.uiState.value.failure)
        assertThat(first.fileName).isEqualTo("Broken.gpx")

        val after = incomingViewModel(repo, savedState = savedState.copied())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { after.uiState.collect {} }
        advanceUntilIdle()
        assertThat(after.uiState.value.failure).isEqualTo(first)
        after.onDismissFailure(first.token)
        advanceUntilIdle()
        // The second file has no name to give.
        val second = checkNotNull(after.uiState.value.failure)
        assertThat(second.reason).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(second.fileName).isNull()

        // A repeated dismissal of the first never takes down the second unread.
        after.onDismissFailure(first.token)
        advanceUntilIdle()
        assertThat(after.uiState.value.failure).isEqualTo(second)
        after.onDismissFailure(second.token)
        advanceUntilIdle()
        assertThat(after.uiState.value.failure).isNull()
    }

    @Test
    fun aLaunchLookingForAnUnfinishedRecordingStillGivesTheFileThatOpenedItTheMap() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val recording = FakeRecordingController()
        val viewModel = incomingViewModel(repo, recording = recording)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        // Every launch passes through this, usually to find that there is no such recording.
        recording.setSessionState(RecordingSessionState(phase = RecordingPhase.RECOVERING))
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()

        val request = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(viewModel.onOpeningHike(request.token)).isTrue()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.landedNotice).isNull()
    }

    @Test
    fun aRecordingTheLaunchBringsBackKeepsTheMapFromAFileOpenedMeanwhile() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val recording = FakeRecordingController()
        recording.setSessionState(RecordingSessionState(phase = RecordingPhase.RECOVERING))
        val viewModel = incomingViewModel(repo, recording = recording)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        recording.setSessionState(RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "kept"))
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(viewModel.uiState.value.landedNotice).isNotNull()
    }

    private fun incomingViewModel(
        repo: HikeRepository,
        savedState: SavedStateHandle = SavedStateHandle(),
        recording: FakeRecordingController = FakeRecordingController()
    ) = IncomingGpxImportViewModel(
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = recording,
        trailWalkController = FakeTrailWalkController(),
        mapFocusGate = MapFocusGate(),
        landings = GpxImportLandings(),
        savedState = savedState
    )

    private fun SavedStateHandle.copied(): SavedStateHandle = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private suspend fun hikeIdTitled(repo: FakeHikeRepository, title: String): HikeId =
        repo.hikes.first().single { it.displayTitle == title }.id

    /**
     * Another app's provider that takes no notice of a cancelled read of [stuckUri]: it goes on
     * until [answer], and only then does the import see the file.
     */
    private class DeafProviderRepository(
        private val files: FakeHikeRepository,
        private val stuckUri: String,
        private val answer: CompletableDeferred<Unit>
    ) : HikeRepository by files {
        override suspend fun importIncomingGpxUri(
            uriString: String,
            requireGpxFileName: Boolean,
            chooser: GpxTrackChooser
        ): GpxImportResult = withContext(NonCancellable) {
            if (uriString == stuckUri) answer.await()
            files.importIncomingGpxUri(uriString, requireGpxFileName, chooser)
        }
    }

    private companion object {
        const val THREE_DAYS_URI = "content://com.example.mail.attachments/message/7/attachment/2"
        const val LOOP_URI = "content://com.android.externalstorage.documents/document/primary%3AThumsee.gpx"
        const val CROWDED_URI = "content://com.example.cloud.documents/document/7"
        const val BROKEN_URI = "content://com.android.externalstorage.documents/document/primary%3ABroken.gpx"
    }
}
