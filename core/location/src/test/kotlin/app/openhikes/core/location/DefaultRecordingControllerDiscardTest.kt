package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultRecordingControllerDiscardTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun journalDeletionFailureKeepsTheRecordingUntilARetriedDiscardSettles() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val hikeRepository = LocalFakeHikeRepository()
        val harness = createHarness(dispatcher, journalDir, hikeRepository)
        val sessionId = try {
            val sessionId = harness.startRecordingWithDrawableLeg()
            harness.controller.flushJournal()

            val discarded = journalDir.whileReadOnly { harness.controller.discardSession(sessionId) }

            assertThat(discarded).isFalse()
            val failed = harness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isInstanceOf(RecordingFailure.Discard::class.java)
            assertThat(failed.sessionId).isEqualTo(sessionId)
            assertThat(harness.journal.journalFile.exists()).isTrue()
            assertThat(harness.journal.metadataFile.exists()).isTrue()
            // The draft goes only after the journal, so nothing of the recording is half gone.
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNotNull()

            assertThat(harness.controller.discardSession(sessionId)).isTrue()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(harness.controller.state.value.sessionId).isNull()
            assertThat(harness.journal.journalFile.exists()).isFalse()
            assertThat(harness.journal.metadataFile.exists()).isFalse()
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNull()
            sessionId
        } finally {
            harness.scope.cancel()
        }

        assertRelaunchRestoresNothing(dispatcher, journalDir, hikeRepository, sessionId)
    }

    @Test
    fun draftDeletionFailureKeepsTheSessionUntilARetriedDiscardRemovesTheDraft() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val hikeRepository = LocalFakeHikeRepository()
        val harness = createHarness(dispatcher, journalDir, hikeRepository)
        val sessionId = try {
            val sessionId = harness.startRecordingWithDrawableLeg()
            hikeRepository.nextDeleteRecordingDraftFailure = IOException("Database is locked")

            assertThat(harness.controller.discardSession(sessionId)).isFalse()
            val failed = harness.controller.state.value
            assertThat(failed.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(failed.failure).isInstanceOf(RecordingFailure.Discard::class.java)
            assertThat(failed.sessionId).isEqualTo(sessionId)
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNotNull()

            assertThat(harness.controller.discardSession(sessionId)).isTrue()
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(harness.journal.journalFile.exists()).isFalse()
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNull()
            sessionId
        } finally {
            harness.scope.cancel()
        }

        assertRelaunchRestoresNothing(dispatcher, journalDir, hikeRepository, sessionId)
    }

    @Test
    fun relaunchAfterAFailedDraftDeletionDoesNotRestoreTheDiscardedRecording() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val hikeRepository = LocalFakeHikeRepository()
        val harness = createHarness(dispatcher, journalDir, hikeRepository)
        val sessionId = try {
            val sessionId = harness.startRecordingWithDrawableLeg()
            hikeRepository.nextDeleteRecordingDraftFailure = IOException("Database is locked")

            assertThat(harness.controller.discardSession(sessionId)).isFalse()
            // The journal is deleted before the draft, so only the draft outlives the failure.
            assertThat(harness.journal.journalFile.exists()).isFalse()
            assertThat(harness.journal.metadataFile.exists()).isFalse()
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNotNull()
            sessionId
        } finally {
            // The process dies before the hiker retries.
            harness.scope.cancel()
        }

        assertRelaunchRestoresNothing(dispatcher, journalDir, hikeRepository, sessionId)
    }

    @Test
    fun emptyStopIsNotReportedAsDiscardedWhileItsDraftRemains() = runTest {
        val harness = createHarness(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = tempFolder.newFolder(),
            hikeRepository = LocalFakeHikeRepository()
        )
        try {
            harness.controller.start()
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            assertThat(harness.controller.settledStopDecision(sessionId)?.step).isEqualTo(RecordingStopStep.END_EMPTY)
            harness.hikeRepository.nextDeleteRecordingDraftFailure = IOException("Database is locked")

            assertThat(harness.controller.discardSessionIfEmpty(sessionId))
                .isEqualTo(EmptySessionDiscardResult.CleanupFailed)
            assertThat(harness.controller.state.value.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(harness.controller.state.value.failure).isInstanceOf(RecordingFailure.Discard::class.java)
            assertThat(harness.hikeRepository.observeHike(HikeId(sessionId)).first()).isNotNull()

            assertThat(harness.controller.discardSession(sessionId)).isTrue()
            assertThat(harness.hikeRepository.observeHike(HikeId(sessionId)).first()).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun failedDiscardAfterAFailedSaveOffersFinishingTheDiscardNotRetrySave() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val hikeRepository = LocalFakeHikeRepository()
        val harness = createHarness(dispatcher, tempFolder.newFolder(), hikeRepository)
        try {
            val sessionId = harness.startRecordingWithDrawableLeg()
            hikeRepository.nextFinalizeFailure = IOException("Disk full")
            assertThat(harness.controller.stop(null, null, sessionId).isFailure).isTrue()
            assertThat(harness.controller.state.value.canRetrySave).isTrue()

            hikeRepository.nextDeleteRecordingDraftFailure = IOException("Database is locked")
            assertThat(harness.controller.discardSession(sessionId)).isFalse()

            val failed = harness.controller.state.value
            assertThat(failed.failure).isInstanceOf(RecordingFailure.Discard::class.java)
            assertThat(failed.canRetrySave).isFalse()
            assertThat(harness.controller.retrySave().isFailure).isTrue()
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()?.isRecording).isNotEqualTo(false)

            assertThat(harness.controller.discardSession(sessionId)).isTrue()
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    private suspend fun assertRelaunchRestoresNothing(
        dispatcher: CoroutineDispatcher,
        journalDir: File,
        hikeRepository: LocalFakeHikeRepository,
        sessionId: String
    ) {
        val relaunched = createHarness(dispatcher, journalDir, hikeRepository)
        try {
            relaunched.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(relaunched.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(relaunched.controller.state.value.sessionId).isNull()
            assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNull()
            assertThat(hikeRepository.hikes.first()).isEmpty()
        } finally {
            relaunched.scope.cancel()
        }
    }

    /** A directory that cannot be written refuses to unlink the journal files inside it. */
    private suspend fun <T> File.whileReadOnly(block: suspend () -> T): T {
        setWritable(false)
        try {
            assumeFalse("Directory permissions are ignored for this user", canWrite())
            return block()
        } finally {
            setWritable(true)
        }
    }

    private suspend fun Harness.startRecordingWithDrawableLeg(): String {
        controller.start()
        val sessionId = checkNotNull(controller.state.value.sessionId)
        locationFeed.emitFix(fixAt(lat = 47.71842, clock = clock))
        clock.advanceBy(Duration.ofSeconds(10))
        locationFeed.emitFix(fixAt(lat = 47.71900, clock = clock))
        assertThat(controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
        assertThat(hikeRepository.observeHike(HikeId(sessionId)).first()).isNotNull()
        return sessionId
    }

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        journalDir: File,
        hikeRepository: LocalFakeHikeRepository
    ): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = DefaultHikeReminderController(
                LocalFakeHikeReminderNotifier(),
                userSettingsRepository,
                hikeClock,
                scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(clock, journal, locationFeed, hikeRepository, scope, controller)
    }

    private fun fixAt(lat: Double, clock: TestClock): LocationFix = LocationFix(
        latitude = lat,
        longitude = 12.83177,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    private data class Harness(
        val clock: TestClock,
        val journal: TrackJournal,
        val locationFeed: LocalFakeLocationFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val scope: CoroutineScope,
        val controller: DefaultRecordingController
    )
}
