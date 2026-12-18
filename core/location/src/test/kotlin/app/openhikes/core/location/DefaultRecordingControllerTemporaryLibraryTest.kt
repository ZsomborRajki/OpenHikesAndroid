package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A launch whose hike library could not be opened neither recovers nor starts a recording: a hike
 * saved into the temporary stand-in would be gone with the launch, and the save would have deleted
 * the journal that was its only copy. The journal waits, untouched, for a launch that can save it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultRecordingControllerTemporaryLibraryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aStoppedRecordingIsKeptInItsJournalUntilALaunchWhoseLibraryIsDurableSavesIt() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        writeJournal(journalDir, dispatcher, title = "Stopped Before The Update", stopped = true)
        val onDisk = journalFiles(journalDir)

        val temporary = createHarness(dispatcher, journalDir, TEMPORARY)
        try {
            temporary.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(temporary.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(temporary.hikeRepository.hikes.first()).isEmpty()
            assertThat(journalFiles(journalDir)).isEqualTo(onDisk)
        } finally {
            temporary.scope.cancel()
        }

        val durable = createHarness(dispatcher, journalDir, LibraryStorage.Durable)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(durable.hikeRepository.hikes.first().map { it.title })
                .containsExactly("Stopped Before The Update")
            assertThat(File(journalDir, JOURNAL_FILE_NAME).exists()).isFalse()
        } finally {
            durable.scope.cancel()
        }
    }

    @Test
    fun aRecordingUnderWayIsNotResumedAndNoNewOneStartsOverItsJournal() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        writeJournal(journalDir, dispatcher, title = "Under Way", stopped = false)
        val onDisk = journalFiles(journalDir)
        val harness = createHarness(dispatcher, journalDir, TEMPORARY)
        try {
            harness.controller.recoverOpenSession(automaticallyResume = true)
            harness.controller.start()

            val state = harness.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(state.failure).isEqualTo(RecordingFailure.LibraryUnavailable)
            assertThat(state.sessionId).isNull()
            assertThat(state.canRetrySave).isFalse()

            harness.controller.onPermissionResult(grantedFine = true)

            assertThat(harness.controller.state.value.failure).isEqualTo(RecordingFailure.LibraryUnavailable)
            assertThat(harness.hikeRepository.hikes.first()).isEmpty()
            assertThat(harness.serviceBridge.ensureStartedCount).isEqualTo(0)
            assertThat(journalFiles(journalDir)).isEqualTo(onDisk)
        } finally {
            harness.scope.cancel()
        }
    }

    private suspend fun writeJournal(
        directory: File,
        dispatcher: CoroutineDispatcher,
        title: String,
        stopped: Boolean
    ) {
        val clock = TestClock()
        val journal = TrackJournal(directory, clock, dispatcher)
        val t0 = clock.now().toEpochMilli()
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = t0, title = title)
        journal.append(pointAt(t0, 47.71842))
        journal.append(pointAt(t0 + 10_000L, 47.71900))
        if (stopped) journal.finish(t0 + 20_000L) else journal.close()
    }

    /** Every file the journal keeps, with its bytes, so a test sees any change at all. */
    private fun journalFiles(directory: File): Map<String, List<Byte>> = directory.walkTopDown()
        .filter { it.isFile }
        .associate { it.relativeTo(directory).path to it.readBytes().toList() }
        .also { files -> assertThat(files).containsKey(JOURNAL_FILE_NAME) }

    private fun pointAt(epochMillis: Long, lat: Double) = RecordingPoint(
        latitude = lat,
        longitude = 12.83177,
        timestampEpochMillis = epochMillis,
        horizontalAccuracyMeters = 4.0,
        elevationMeters = 540.0,
        flags = RecordingPointFlags.NONE
    )

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        journalDir: File,
        libraryStorage: LibraryStorage
    ): Harness {
        val clock = TestClock()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val hikeRepository = LocalFakeHikeRepository()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val serviceBridge = LocalFakeServiceBridge()
        val controller = DefaultRecordingController(
            clock = clock,
            locationFeed = LocalFakeLocationFeed(),
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = TrackJournal(journalDir, clock, dispatcher, flushScope = scope),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            serviceBridge = serviceBridge,
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = userSettingsRepository,
                clock = clock,
                applicationScope = scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope,
            libraryStorage = libraryStorage
        )
        return Harness(scope, hikeRepository, serviceBridge, controller)
    }

    private data class Harness(
        val scope: CoroutineScope,
        val hikeRepository: LocalFakeHikeRepository,
        val serviceBridge: LocalFakeServiceBridge,
        val controller: DefaultRecordingController
    )

    private companion object {
        val TEMPORARY = LibraryStorage { LibraryStorageState.TEMPORARY }
        const val JOURNAL_FILE_NAME = TrackJournal.JOURNAL_FILE_NAME
    }
}
