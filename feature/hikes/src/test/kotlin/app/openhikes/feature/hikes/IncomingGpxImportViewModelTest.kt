package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.location.TrailWalkStartNotice
import app.openhikes.core.map.MapFocus
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.model.TrailWalkPhase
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingGpxImportViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun asksWhichTracksOfAMultiTrackFileToKeepAndOpensTheFirstKeptOnce() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        advanceUntilIdle()

        // A file holding several tracks waits on the same choice the library's picker asks.
        val choice = checkNotNull(viewModel.uiState.value.trackChoice)
        assertThat(choice.question.tracks.map { it.title }).containsExactly(DAY_ONE_TITLE, DAY_TWO_TITLE).inOrder()
        assertThat(repo.hikes.first()).isEmpty()

        viewModel.onToggleTrack(0)
        viewModel.onConfirmTrackChoice()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.trackChoice).isNull()
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(DAY_TWO_TITLE)
        val request = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(request.hikeId).isEqualTo(hikeIdTitled(repo, DAY_TWO_TITLE))
        assertThat(viewModel.uiState.value.failure).isNull()

        viewModel.onOpeningHike(request.token)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
    }

    @Test
    fun genericallyTypedFileIsImportedOnlyWhenItsDisplayNameIsGpx() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "notes.txt")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI, requireGpxFileName = true)
        advanceUntilIdle()
        val failure = checkNotNull(viewModel.uiState.value.failure)
        assertThat(failure.reason).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(repo.hikes.first()).isEmpty()

        viewModel.onDismissFailure(failure.token)
        advanceUntilIdle()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        viewModel.onIncomingGpx(LOOP_URI, requireGpxFileName = true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failure).isNull()
        assertThat(viewModel.uiState.value.hikeToOpen).isNotNull()
    }

    @Test
    fun cancellingTheTrackChoiceImportsNothingAndOpensNothing() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        advanceUntilIdle()
        viewModel.onCancelTrackChoice()
        advanceUntilIdle()

        assertThat(repo.hikes.first()).isEmpty()
        assertThat(viewModel.uiState.value.trackChoice).isNull()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(viewModel.uiState.value.failure).isNull()
    }

    @Test
    fun explainsWhyAFileCouldNotBeImportedUntilDismissed() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(BROKEN_URI, "<gpx><trk>".encodeToByteArray(), "Broken.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(BROKEN_URI)
        advanceUntilIdle()

        val failure = checkNotNull(viewModel.uiState.value.failure)
        assertThat(failure.reason).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(failure.fileName).isEqualTo("Broken.gpx")
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(repo.hikes.first()).isEmpty()

        viewModel.onDismissFailure(failure.token)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failure).isNull()
    }

    @Test
    fun importsFilesHandedOverBackToBackInArrivalOrderWithoutDroppingOne() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        // The second file waits behind the first file's track choice.
        assertThat(repo.hikes.first()).isEmpty()
        viewModel.onConfirmTrackChoice()
        advanceUntilIdle()

        assertThat(repo.hikes.first().map { it.displayTitle })
            .containsExactly(DAY_ONE_TITLE, DAY_TWO_TITLE, TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        val latest = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(latest.hikeId).isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))

        // Acknowledging an older request never swallows the newer one waiting to open.
        viewModel.onOpeningHike(latest.token - 1)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isEqualTo(latest)
    }

    @Test
    fun aOneTrackFileOpensItsHikeAndSaysWhatItsCapsLeftOutUntilDismissed() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(201, 201), "Crowded.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()

        // The hike is kept and opened: the route and the first places are fine, the cap is policy.
        val request = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(request.hikeId).isEqualTo(hikeIdTitled(repo, CrowdedTrailFixture.TITLE))
        val shown = checkNotNull(viewModel.uiState.value.importReport)
        assertThat(shown.report).isEqualTo(
            GpxImportReport(importedCount = 1, offeredTrackCount = 1, placesPastLimit = 1, photoMarkersPastLimit = 1)
        )
        viewModel.onOpeningHike(request.token)
        advanceUntilIdle()
        // Opening the hike is not reading the report.
        assertThat(viewModel.uiState.value.importReport).isEqualTo(shown)

        viewModel.onDismissImportReport(shown.token)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.importReport).isNull()
    }

    @Test
    fun aFileThatLeftNothingOutOpensItsHikeWithNothingMoreToSay() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(200, 200), "Crowded.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hikeToOpen).isNotNull()
        assertThat(viewModel.uiState.value.importReport).isNull()
    }

    @Test
    fun aFileWhoseChoiceAlreadySaidWhatItLeavesOutSaysNothingMoreOnceImported() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TestFixtures.thumseeThreeDaysGpxBytes(), "thumsee-three-days.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        advanceUntilIdle()
        assertThat(checkNotNull(viewModel.uiState.value.trackChoice).question.waypointsOffTrack).isEqualTo(1)
        viewModel.onConfirmTrackChoice()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hikeToOpen).isNotNull()
        assertThat(viewModel.uiState.value.importReport).isNull()
    }

    @Test
    fun eachFileHandedOverSaysWhatItLeftOutInTurnAndADismissalClearsOnlyItsOwn() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(201, 0), "Crowded.gpx")
        repo.registerUriPayload(PHOTOS_URI, CrowdedTrailFixture.gpxBytes(0, 203), "Photos.gpx")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        viewModel.onIncomingGpx(PHOTOS_URI)
        advanceUntilIdle()

        val first = checkNotNull(viewModel.uiState.value.importReport)
        assertThat(first.report.placesPastLimit to first.report.photoMarkersPastLimit).isEqualTo(1 to 0)
        viewModel.onDismissImportReport(first.token)
        advanceUntilIdle()
        val second = checkNotNull(viewModel.uiState.value.importReport)
        assertThat(second.report.placesPastLimit to second.report.photoMarkersPastLimit).isEqualTo(0 to 3)

        // A repeated dismissal of the first never takes down the second unread.
        viewModel.onDismissImportReport(first.token)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.importReport).isEqualTo(second)
        viewModel.onDismissImportReport(second.token)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.importReport).isNull()
    }

    @Test
    fun aReportTheSystemEndedTheAppUnderComesBackUntilDismissed() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(201, 0), "Crowded.gpx")
        repo.registerUriPayload(PHOTOS_URI, CrowdedTrailFixture.gpxBytes(0, 203), "Photos.gpx")
        val savedState = SavedStateHandle()
        val before = incomingViewModel(repo, savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { before.uiState.collect {} }
        before.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()
        val unread = checkNotNull(before.uiState.value.importReport)

        // The process ends with the report up; the activity's saved state is all that is left.
        val restoredState = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any>(it) })
        val after = incomingViewModel(repo, savedState = restoredState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { after.uiState.collect {} }
        advanceUntilIdle()
        assertThat(after.uiState.value.importReport).isEqualTo(unread)
        assertThat(after.uiState.value.hikeToOpen).isNull()

        // A file handed over afterwards queues behind it, and never takes its token.
        after.onIncomingGpx(PHOTOS_URI)
        advanceUntilIdle()
        assertThat(after.uiState.value.importReport).isEqualTo(unread)
        after.onDismissImportReport(unread.token)
        advanceUntilIdle()
        val next = checkNotNull(after.uiState.value.importReport)
        assertThat(next.token).isNotEqualTo(unread.token)
        assertThat(next.report.photoMarkersPastLimit).isEqualTo(3)
        after.onDismissImportReport(next.token)
        advanceUntilIdle()
        assertThat(after.uiState.value.importReport).isNull()

        // Once read, it stays read through another restart.
        val again = incomingViewModel(
            repo,
            savedState = SavedStateHandle(restoredState.keys().associateWith { restoredState.get<Any>(it) })
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { again.uiState.collect {} }
        advanceUntilIdle()
        assertThat(again.uiState.value.importReport).isNull()
    }

    @Test
    fun theNamesOfPicturesLeftOutComeBackWithTheirReport() = runTest {
        val fake = FakeHikeRepository()
        fake.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.zip")
        val unopened = LeftOutPhotos(count = 4, fileNames = listOf("photo-1.tiff", "photo-2.tiff", "photo-5.jp2"))
        val tooLarge = LeftOutPhotos(count = 1, fileNames = listOf("photo-7.dng"))
        val repo = object : HikeRepository by fake {
            override suspend fun importIncomingGpxUri(
                uriString: String,
                requireGpxFileName: Boolean,
                chooser: GpxTrackChooser
            ): GpxImportResult = (fake.importGpxUri(uriString, chooser) as GpxImportResult.Success)
                .copy(unopenedPhotos = unopened, tooLargePhotos = tooLarge)
        }
        val savedState = SavedStateHandle()
        val before = incomingViewModel(repo, savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { before.uiState.collect {} }
        before.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        val unread = checkNotNull(before.uiState.value.importReport)
        assertThat(unread.report.unopenedPhotos).isEqualTo(unopened)
        assertThat(unread.report.tooLargePhotos).isEqualTo(tooLarge)

        val after = incomingViewModel(repo, savedState = savedState.copied())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { after.uiState.collect {} }
        advanceUntilIdle()

        assertThat(after.uiState.value.importReport).isEqualTo(unread)
    }

    @Test
    fun aReportAnEarlierVersionSavedWithoutNamesIsStillTold() = runTest {
        // What the version before kept: the token, then the counts.
        val savedState = SavedStateHandle(mapOf("incoming_gpx_pending_reports" to longArrayOf(7, 1, 1, 0, 0, 2)))
        val viewModel = incomingViewModel(FakeHikeRepository(), savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        advanceUntilIdle()

        val report = GpxImportReport(importedCount = 1, offeredTrackCount = 1, photosLeftOut = 2)
        assertThat(viewModel.uiState.value.importReport).isEqualTo(IncomingImportReport(token = 7, report = report))
    }

    @Test
    fun aHikeOpenedWhileTheFileIsReadKeepsTheMapAndTheImportIsSaidWithOpen() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val viewModel = incomingViewModel(repo, gate)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        gate.observe(OTHER_HIKE)
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()

        // The hike is kept, and said, but the hike the hiker opened keeps the map.
        val loopId = hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        val notice = checkNotNull(viewModel.uiState.value.landedNotice)
        assertThat(notice.hikeId).isEqualTo(loopId)
        assertThat(notice.title).isEqualTo(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(notice.hikeCount).isEqualTo(1)

        viewModel.onDismissLandedNotice(notice.token)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.landedNotice).isNull()
    }

    @Test
    fun aRotationOrATripAwayAndBackLeavesTheImportFreeToOpenItsHike() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val viewModel = incomingViewModel(repo, gate)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        // The recreated shell reports the same back stack it restored.
        gate.observe(HOME.copy())
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()

        val request = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(request.hikeId).isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))
        assertThat(viewModel.onOpeningHike(request.token)).isTrue()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(viewModel.uiState.value.landedNotice).isNull()
    }

    @Test
    fun aChoiceMadeBeforeTheHikeGotToOpenStillWins() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val viewModel = incomingViewModel(repo, gate)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        val request = checkNotNull(viewModel.uiState.value.hikeToOpen)

        // The app was in the background when the import ended, and came back through a widget's link.
        gate.noteChoice()

        assertThat(viewModel.onOpeningHike(request.token)).isFalse()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(checkNotNull(viewModel.uiState.value.landedNotice).hikeId).isEqualTo(request.hikeId)
    }

    @Test
    fun aWalkStartedWhileTheFileIsReadKeepsTheMapButOneAlreadyGoingDoesNot() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val walk = FakeTrailWalkController()
        val viewModel = incomingViewModel(repo, gate, walk = walk)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        // The walk starts before the shell has drawn again, as it would from a notification.
        val walking = TrailWalkSessionState(walkedHikeId = HikeId("walked"), phase = TrailWalkPhase.FOLLOWING)
        walk.setSession(walking)
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        val notice = checkNotNull(viewModel.uiState.value.landedNotice)
        viewModel.onDismissLandedNotice(notice.token)

        // A file opened during the same walk is the newest choice, and opens.
        viewModel.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()
        assertThat(checkNotNull(viewModel.uiState.value.hikeToOpen).hikeId)
            .isEqualTo(hikeIdTitled(repo, CrowdedTrailFixture.TITLE))
    }

    @Test
    fun aWalkThatEndsOrStartsByItselfWhileTheFileIsReadLeavesItTheMap() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val walked = HikeId("walked")
        val walk = FakeTrailWalkController().apply {
            setSession(TrailWalkSessionState(walkedHikeId = walked, phase = TrailWalkPhase.FOLLOWING))
        }
        val viewModel = incomingViewModel(repo, gate, walk = walk)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        // The walk ends on its own, left too long or at its end, as coming back to the app can do.
        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        walk.setSession(TrailWalkSessionState())
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()
        val first = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(viewModel.onOpeningHike(first.token)).isTrue()

        // Movement along a trail starts a walk by itself: the hiker chose nothing.
        repo.importGate = CompletableDeferred()
        viewModel.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()
        walk.setSession(
            TrailWalkSessionState(
                walkedHikeId = walked,
                phase = TrailWalkPhase.FOLLOWING,
                startNotice = TrailWalkStartNotice(walked, "Walked")
            )
        )
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.landedNotice).isNull()
        assertThat(checkNotNull(viewModel.uiState.value.hikeToOpen).hikeId)
            .isEqualTo(hikeIdTitled(repo, CrowdedTrailFixture.TITLE))
    }

    @Test
    fun aSecondFileLandingWhileANoticeIsUpCountsIntoIt() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val viewModel = incomingViewModel(repo, gate)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        // The hiker opens another hike before either file is read.
        gate.observe(OTHER_HIKE)
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        val notice = checkNotNull(viewModel.uiState.value.landedNotice)
        assertThat(notice.hikeCount).isEqualTo(2)
        assertThat(notice.hikeId).isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))
    }

    @Test
    fun aSecondFileOutranksTheFirstStillBeingRead() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val viewModel = incomingViewModel(repo, gate)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()
        viewModel.onIncomingGpx(LOOP_URI)
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()

        // Both are kept; only the newest takes the map, and the first is said instead.
        assertThat(checkNotNull(viewModel.uiState.value.landedNotice).hikeId)
            .isEqualTo(hikeIdTitled(repo, CrowdedTrailFixture.TITLE))
        assertThat(checkNotNull(viewModel.uiState.value.hikeToOpen).hikeId)
            .isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))
    }

    @Test
    fun aHikeStillWaitingToOpenWhenANewerFileLandsIsSaidRatherThanLost() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val viewModel = incomingViewModel(repo, MapFocusGate().apply { observe(HOME) })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        // Out of sight, nothing opens the first file's hike before the second file lands.
        viewModel.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()
        val waiting = checkNotNull(viewModel.uiState.value.hikeToOpen)
        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()

        assertThat(checkNotNull(viewModel.uiState.value.landedNotice).hikeId).isEqualTo(waiting.hikeId)
        assertThat(checkNotNull(viewModel.uiState.value.hikeToOpen).hikeId)
            .isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))
    }

    @Test
    fun tracksChosenAfterTheHikerMovedOnLandAsANoticeCountingEveryHike() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        val gate = MapFocusGate().apply { observe(HOME) }
        val viewModel = incomingViewModel(repo, gate)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        advanceUntilIdle()
        // The hiker entered Search before the file was read and its question came up.
        gate.observe(HOME.copy(isSearching = true))
        checkNotNull(repo.importGate).complete(Unit)
        advanceUntilIdle()
        checkNotNull(viewModel.uiState.value.trackChoice)
        viewModel.onConfirmTrackChoice()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        val notice = checkNotNull(viewModel.uiState.value.landedNotice)
        assertThat(notice.hikeCount).isEqualTo(2)
        assertThat(notice.hikeId).isEqualTo(hikeIdTitled(repo, DAY_ONE_TITLE))
    }

    @Test
    fun aLibraryImportLandsTheSameWayAsAFileFromAnotherApp() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.importGpxUri(LOOP_URI, GpxTrackChoiceHolder())
        val loop = repo.hikes.first().single()
        val gate = MapFocusGate().apply { observe(HOME) }
        val landings = GpxImportLandings()
        val viewModel = incomingViewModel(repo, gate, landings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        landings.land(GpxImportLanding(gate.claim(underWay = null), listOf(loop)))
        advanceUntilIdle()
        val request = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(request.hikeId).isEqualTo(loop.id)
        assertThat(viewModel.onOpeningHike(request.token)).isTrue()

        val stale = gate.claim(underWay = null)
        gate.observe(OTHER_HIKE)
        landings.land(GpxImportLanding(stale, listOf(loop)))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(checkNotNull(viewModel.uiState.value.landedNotice).hikeId).isEqualTo(loop.id)
    }

    @Test
    fun anImportTheSystemEndedTheAppUnderNeverTakesTheMapAfterward() = runTest {
        val repo = FakeHikeRepository().apply { importGate = CompletableDeferred() }
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val savedState = SavedStateHandle()
        val reading = incomingViewModel(repo, MapFocusGate().apply { observe(HOME) }, savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { reading.uiState.collect {} }
        reading.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()

        // The process ends mid-read: a new process has a new gate and only the saved state.
        val restored = incomingViewModel(repo, MapFocusGate(), savedState = savedState.copied())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.uiState.collect {} }
        advanceUntilIdle()
        assertThat(restored.uiState.value.hikeToOpen).isNull()
        assertThat(restored.uiState.value.landedNotice).isNull()
    }

    @Test
    fun aHikeStillWaitingToOpenWhenTheSystemEndedTheAppComesBackAsANotice() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val savedState = SavedStateHandle()
        val before = incomingViewModel(repo, MapFocusGate().apply { observe(HOME) }, savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { before.uiState.collect {} }
        before.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        val waiting = checkNotNull(before.uiState.value.hikeToOpen)

        val after = incomingViewModel(repo, MapFocusGate(), savedState = savedState.copied())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { after.uiState.collect {} }
        advanceUntilIdle()
        assertThat(after.uiState.value.hikeToOpen).isNull()
        val notice = checkNotNull(after.uiState.value.landedNotice)
        assertThat(notice.hikeId).isEqualTo(waiting.hikeId)
        assertThat(notice.title).isEqualTo(TestFixtures.THUMSEE_LOOP_FAST_TITLE)

        // Opened before the end, it would not have come back.
        assertThat(before.onOpeningHike(waiting.token)).isTrue()
        val again = incomingViewModel(repo, MapFocusGate(), savedState = savedState.copied())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { again.uiState.collect {} }
        advanceUntilIdle()
        assertThat(again.uiState.value.landedNotice).isNull()
    }

    @Test
    fun severalFilesSharedTogetherLandOnceAndSayOneSummaryThatOutlivesTheProcess() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(BROKEN_URI, "<gpx><trk>".encodeToByteArray(), "Broken.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(201, 0), "Crowded.gpx")
        val savedState = SavedStateHandle()
        val viewModel = incomingViewModel(repo, MapFocusGate().apply { observe(HOME) }, savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpxFiles(listOf(LOOP_URI, BROKEN_URI, CROWDED_URI, LOOP_URI))
        advanceUntilIdle()

        // One summary rather than a failure dialog and a report: the broken file and the crowded one named.
        val state = viewModel.uiState.value
        assertThat(state.failure).isNull()
        assertThat(state.importReport).isNull()
        val summary = checkNotNull(state.importSummary)
        assertThat(summary.summary.importedHikeCount).isEqualTo(2)
        assertThat(summary.summary.failures.map { it.fileName }).containsExactly("Broken.gpx")
        assertThat(summary.summary.leftOut.map { it.fileName }).containsExactly("Crowded.gpx")
        assertThat(repo.importedUris).containsExactly(LOOP_URI, BROKEN_URI, CROWDED_URI).inOrder()
        // The last file's hike takes the map, once.
        val request = checkNotNull(state.hikeToOpen)
        assertThat(request.hikeId).isEqualTo(hikeIdTitled(repo, CrowdedTrailFixture.TITLE))

        val after = incomingViewModel(repo, savedState = savedState.copied())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { after.uiState.collect {} }
        advanceUntilIdle()
        assertThat(after.uiState.value.importSummary).isEqualTo(summary)
        after.onDismissImportSummary(summary.token)
        advanceUntilIdle()
        assertThat(after.uiState.value.importSummary).isNull()
    }

    @Test
    fun aFileSharedWhileABatchAsksWhichTracksWaitsForTheAnswerAndThenOutranksTheBatch() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        val viewModel = incomingViewModel(repo, MapFocusGate().apply { observe(HOME) })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpxFiles(listOf(TRAVERSE_URI, LOOP_URI))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.trackChoice?.question?.fileName).isEqualTo("Traverse.gpx")
        viewModel.onIncomingGpx(CROWDED_URI)
        advanceUntilIdle()
        // The question stays the batch's: the newer file waits its turn.
        assertThat(viewModel.uiState.value.trackChoice?.question?.fileName).isEqualTo("Traverse.gpx")
        assertThat(repo.importedUris).doesNotContain(CROWDED_URI)

        // Cancelling skips that file alone; the batch goes on to the next.
        viewModel.onCancelTrackChoice()
        advanceUntilIdle()

        assertThat(repo.hikes.first().map { it.displayTitle })
            .containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE, CrowdedTrailFixture.TITLE)
        val state = viewModel.uiState.value
        assertThat(state.importSummary).isNull()
        // The file shared later is the newer choice: it takes the map, and the batch is said.
        assertThat(state.hikeToOpen?.hikeId).isEqualTo(hikeIdTitled(repo, CrowdedTrailFixture.TITLE))
        assertThat(state.landedNotice?.hikeId).isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))
    }

    @Test
    fun aShareOfSeveralFilesShowsItsProgressCanBeStoppedAndIsSaidAfterTheSystemEndsTheApp() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.gpx")
        repo.registerUriPayload(BROKEN_URI, "<gpx><trk>".encodeToByteArray(), "Broken.gpx")
        repo.importGatesByUri[CROWDED_URI] = CompletableDeferred()
        val savedState = SavedStateHandle()
        val viewModel = incomingViewModel(repo, savedState = savedState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpxFiles(listOf(LOOP_URI, CROWDED_URI, BROKEN_URI))
        advanceUntilIdle()
        // A slow cloud file: the share says where it is rather than leave nothing on the screen.
        val notice = checkNotNull(viewModel.uiState.value.importProgress)
        assertThat(notice.progress).isEqualTo(GpxImportProgress(position = 2, total = 3))

        // The system ends the app now: the share is not resumed, but said when the hiker returns.
        val restored = incomingViewModel(repo, savedState = savedState.copied())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.uiState.collect {} }
        advanceUntilIdle()
        val interrupted = checkNotNull(restored.uiState.value.importSummary).summary
        assertThat(interrupted.importedHikeCount).isEqualTo(1)
        assertThat(interrupted.stoppedCount).isEqualTo(2)

        viewModel.onStopImport(notice.token)
        advanceUntilIdle()
        val stopped = viewModel.uiState.value
        assertThat(stopped.importProgress).isNull()
        assertThat(checkNotNull(stopped.importSummary).summary.stoppedCount).isEqualTo(2)
        assertThat(repo.importedUris).doesNotContain(BROKEN_URI)
    }

    @Test
    fun aFileOfAMixedShareIsReadOnlyIfItsNameSaysGpx() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        repo.registerUriPayload(CROWDED_URI, CrowdedTrailFixture.gpxBytes(0, 0), "Crowded.jpg")
        val viewModel = incomingViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpxFiles(listOf(LOOP_URI, CROWDED_URI), needingGpxFileName = setOf(LOOP_URI, CROWDED_URI))
        advanceUntilIdle()

        val summary = checkNotNull(viewModel.uiState.value.importSummary).summary
        assertThat(summary.importedHikeCount).isEqualTo(1)
        assertThat(summary.failures.map { it.fileName }).containsExactly("Crowded.jpg")
        assertThat(repo.importedUris).containsExactly(LOOP_URI)
    }

    private fun incomingViewModel(
        repo: HikeRepository,
        gate: MapFocusGate = MapFocusGate(),
        landings: GpxImportLandings = GpxImportLandings(),
        savedState: SavedStateHandle = SavedStateHandle(),
        recording: FakeRecordingController = FakeRecordingController(),
        walk: FakeTrailWalkController = FakeTrailWalkController()
    ) = IncomingGpxImportViewModel(repo, FakeUserSettingsRepository(), recording, walk, gate, landings, savedState)

    private fun SavedStateHandle.copied(): SavedStateHandle = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private suspend fun hikeIdTitled(repo: FakeHikeRepository, title: String): HikeId =
        repo.hikes.first().single { it.displayTitle == title }.id

    private companion object {
        val HOME = MapFocus(screens = listOf("home"))
        val OTHER_HIKE = MapFocus(screens = listOf("home", "hike-other"))
        const val TRAVERSE_URI = "content://com.example.mail.attachments/message/7/attachment/2"
        const val LOOP_URI = "content://com.android.externalstorage.documents/document/primary%3AThumsee.gpx"
        const val CROWDED_URI = "content://com.android.externalstorage.documents/document/primary%3ACrowded.gpx"
        const val PHOTOS_URI = "content://com.example.mail.attachments/message/9/attachment/1"
        const val BROKEN_URI = "content://com.android.externalstorage.documents/document/primary%3ABroken.gpx"
        const val DAY_ONE_TITLE = "Thumsee Traverse Day 1"
        const val DAY_TWO_TITLE = "Thumsee Traverse Day 2"
        val TWO_DAY_TRAVERSE_GPX = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikesTests" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><name>$DAY_ONE_TITLE</name><trkseg>
                <trkpt lat="47.7184" lon="12.8318"/>
                <trkpt lat="47.7192" lon="12.8336"/>
                <trkpt lat="47.7201" lon="12.8352"/>
              </trkseg></trk>
              <trk><name>$DAY_TWO_TITLE</name><trkseg>
                <trkpt lat="47.7201" lon="12.8352"/>
                <trkpt lat="47.7213" lon="12.8371"/>
                <trkpt lat="47.7226" lon="12.8390"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
    }
}
