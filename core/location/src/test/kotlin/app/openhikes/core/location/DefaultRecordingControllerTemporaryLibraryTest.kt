package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A launch whose hike library could not be opened records as any launch does, carried by the
 * journal alone, and keeps a stopped recording there rather than saving it into the temporary
 * stand-in. The first launch whose library is durable saves it, as the hike a Stop on that launch
 * would have saved; no launch in between changes it, and no new recording replaces it.
 *
 * Each [launch] is a process: its own engine and journal over the same journal folder, ended by
 * cancelling its scope, which is what a crash, the system or a flat battery does to it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@Suppress("TooManyFunctions")
class DefaultRecordingControllerTemporaryLibraryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aStopWithTheNameQuestionKeepsTheHikeANormalStopWouldSave() = runTest {
        assertKeptHikeMatchesNormalStop(customName = "Ridge Loop", offeredTitle = "Morning Hike near Zermatt")
    }

    /**
     * The tile's and the watch's Stop show no name, so the save takes the best one it has: here
     * the town the start was in, which the launch that saves the hike never hears back about.
     */
    @Test
    fun aStopWithoutTheNameQuestionKeepsTheNameItsSaveWouldHaveTaken() = runTest {
        assertKeptHikeMatchesNormalStop(customName = null, offeredTitle = null)
    }

    @Test
    fun aKeptRecordingWaitsUntouchedAcrossTemporaryLaunchesAndNoNewOneReplacesIt() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val recorded = launch(dispatcher, journalDir, TEMPORARY, clock)
        val sessionId = try {
            walkWithAPause(recorded)
            recorded.controller.stop(customName = "Kept Ridge", offeredTitle = "Morning Hike")
                .exceptionOrNull()
                .let { it as RecordingKeptException }
                .sessionId
        } finally {
            recorded.end()
        }
        val onDisk = journalFiles(journalDir)

        repeat(TEMPORARY_RELAUNCHES) { relaunch ->
            clock.advanceBy(Duration.ofHours(1))
            val temporary = launch(dispatcher, journalDir, TEMPORARY, clock)
            try {
                temporary.controller.recoverOpenSession(automaticallyResume = true)
                temporary.controller.start()
                temporary.controller.onPermissionResult(grantedFine = true)

                val state = temporary.controller.state.value
                assertWithMessage("relaunch $relaunch").that(state.phase).isEqualTo(RecordingPhase.IDLE)
                assertWithMessage("relaunch $relaunch").that(state.keptRecording).isEqualTo(KeptRecording(sessionId))
                assertWithMessage("relaunch $relaunch").that(state.libraryUnavailable).isTrue()
                assertThat(temporary.serviceBridge.ensureStartedCount).isEqualTo(0)
                assertThat(temporary.hikeRepository.hikes.first()).isEmpty()
                assertWithMessage("relaunch $relaunch").that(journalFiles(journalDir)).isEqualTo(onDisk)
            } finally {
                temporary.end()
            }
        }

        val library = LocalFakeHikeRepository()
        val durable = launch(dispatcher, journalDir, LibraryStorage.Durable, clock, library)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)

            val saved = library.getHike(HikeId(sessionId))
            assertThat(saved?.displayTitle).isEqualTo("Kept Ridge")
            assertThat(saved?.isRecording).isFalse()
            assertThat(library.hikes.first()).hasSize(1)
            assertThat(durable.controller.state.value.keptRecording).isNull()
            assertThat(durable.controller.state.value.libraryUnavailable).isFalse()
            assertThat(durable.controller.completedSave.value?.hikeId).isEqualTo(HikeId(sessionId))
            assertThat(journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()

            // Now a new recording can start.
            durable.controller.start()
            assertThat(durable.controller.state.value.sessionId).isNotEqualTo(sessionId)
            assertThat(durable.controller.state.value.isActive).isTrue()
        } finally {
            durable.end()
        }
    }

    @Test
    fun aRecordingUnderWayWhenALaunchCannotOpenTheLibraryKeepsRecordingIntoItsJournal() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val library = LocalFakeHikeRepository()
        val first = launch(dispatcher, journalDir, LibraryStorage.Durable, clock, library)
        val sessionId = try {
            first.controller.start()
            first.emitFix(47.71842)
            clock.advanceBy(Duration.ofSeconds(10))
            first.emitFix(47.71900)
            first.controller.flushJournal()
            checkNotNull(first.controller.state.value.sessionId)
        } finally {
            first.end()
        }
        assertThat(library.getHike(HikeId(sessionId))?.isRecording).isTrue()

        clock.advanceBy(Duration.ofMinutes(1))
        val temporary = launch(dispatcher, journalDir, TEMPORARY, clock)
        try {
            temporary.controller.recoverOpenSession(automaticallyResume = true)
            val resumed = temporary.controller.state.value
            assertThat(resumed.sessionId).isEqualTo(sessionId)
            assertThat(resumed.recoveryState).isEqualTo(RecordingRecoveryState.Resumed)
            assertThat(resumed.libraryUnavailable).isTrue()

            temporary.emitFix(47.72000)
            clock.advanceBy(Duration.ofSeconds(10))
            temporary.emitFix(47.72060)
            assertThat(temporary.controller.stats.value.pointCount).isEqualTo(4)

            val stop = temporary.controller.stop(customName = null, offeredTitle = "Morning Hike")
            assertThat(stop.exceptionOrNull()).isInstanceOf(RecordingKeptException::class.java)
            assertThat(temporary.hikeRepository.hikes.first()).isEmpty()
        } finally {
            temporary.end()
        }

        val durable = launch(dispatcher, journalDir, LibraryStorage.Durable, clock, library)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)

            val saved = checkNotNull(library.getHike(HikeId(sessionId)))
            assertThat(saved.isRecording).isFalse()
            assertThat(saved.route).hasSize(4)
            assertThat(library.hikes.first()).hasSize(1)
        } finally {
            durable.end()
        }
    }

    /**
     * Wherever the process ends on a launch that cannot open the library, nothing written is lost:
     * the next such launch shows the recording as it was, under way or kept, and the next durable
     * one takes it on with every point, the pause, the end and the name the journal held then.
     */
    @Test
    fun theProcessEndingAtAnyStepLosesNothingTheJournalHeld() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = TestClock()
        val steps = recordTakingSnapshots(dispatcher, clock)

        for ((step, files) in steps) {
            val expected = StepContents.of(step)
            clock.advanceBy(Duration.ofMinutes(1))
            val temporary = launch(dispatcher, files.copyTo(step), TEMPORARY, clock)
            try {
                temporary.controller.recoverOpenSession(automaticallyResume = false)
                val state = temporary.controller.state.value
                if (expected.stopped) {
                    assertWithMessage(step).that(state.keptRecording).isNotNull()
                    assertWithMessage(step).that(state.phase).isEqualTo(RecordingPhase.IDLE)
                } else {
                    assertWithMessage(step).that(state.isActive).isTrue()
                    assertWithMessage(step).that(temporary.controller.stats.value.pointCount)
                        .isEqualTo(expected.points)
                }
            } finally {
                temporary.end()
            }

            val library = LocalFakeHikeRepository()
            val durable = launch(dispatcher, files.copyTo("$step-durable"), LibraryStorage.Durable, clock, library)
            try {
                durable.controller.recoverOpenSession(automaticallyResume = false)
                if (!expected.stopped) {
                    assertWithMessage(step).that(durable.controller.stats.value.pointCount).isEqualTo(expected.points)
                    durable.controller.stop(customName = "Ridge Loop", offeredTitle = "Morning Hike")
                }
                val saved = library.hikes.first()
                if (expected.points < 2) {
                    assertWithMessage(step).that(saved).isEmpty()
                } else {
                    assertWithMessage(step).that(saved.map { it.displayTitle }).containsExactly("Ridge Loop")
                    assertWithMessage(step).that(library.lastFinalizedPrepared?.route).hasSize(expected.points)
                }
            } finally {
                durable.end()
            }
        }
    }

    /**
     * Records a walk with a pause on a launch that cannot open the library, and copies the journal
     * folder after each step, as the process would leave it if it ended there.
     */
    private suspend fun recordTakingSnapshots(
        dispatcher: CoroutineDispatcher,
        clock: TestClock
    ): List<Pair<String, File>> {
        val journalDir = tempFolder.newFolder()
        val steps = mutableListOf<Pair<String, File>>()
        val recorded = launch(dispatcher, journalDir, TEMPORARY, clock)
        try {
            recorded.controller.start()
            steps += "started" to snapshot(journalDir)
            recorded.emitFix(47.71842)
            clock.advanceBy(Duration.ofSeconds(10))
            recorded.emitFix(47.71900)
            recorded.controller.flushJournal()
            steps += "two points" to snapshot(journalDir)
            recorded.controller.pause()
            steps += "paused" to snapshot(journalDir)
            clock.advanceBy(Duration.ofMinutes(2))
            recorded.controller.resume()
            steps += "resumed" to snapshot(journalDir)
            recorded.emitFix(47.72000)
            clock.advanceBy(Duration.ofSeconds(10))
            recorded.emitFix(47.72060)
            recorded.controller.flushJournal()
            steps += "four points" to snapshot(journalDir)
            recorded.controller.stop(customName = "Ridge Loop", offeredTitle = "Morning Hike")
            steps += "stopped" to snapshot(journalDir)
        } finally {
            recorded.end()
        }
        return steps
    }

    /** A durable launch that dies after saving a kept recording but before deleting its journal. */
    @Test
    fun aKeptRecordingSavedTwiceIsStillOneHike() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val temporary = launch(dispatcher, journalDir, TEMPORARY, clock)
        try {
            walkWithAPause(temporary)
            temporary.controller.stop(customName = "Ridge Loop", offeredTitle = "Morning Hike")
        } finally {
            temporary.end()
        }
        val kept = snapshot(journalDir)
        val library = LocalFakeHikeRepository()

        repeat(2) {
            kept.copyRecursively(journalDir, overwrite = true)
            val durable = launch(dispatcher, journalDir, LibraryStorage.Durable, clock, library)
            try {
                durable.controller.recoverOpenSession(automaticallyResume = true)
            } finally {
                durable.end()
            }
        }

        assertThat(library.hikes.first().map { it.displayTitle }).containsExactly("Ridge Loop")
    }

    @Test
    fun aRecordingStartedOnATemporaryLaunchMakesNoDraftAndEndsEmptyWithoutAsking() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val temporary = launch(dispatcher, tempFolder.newFolder(), TEMPORARY, TestClock())
        try {
            temporary.controller.start()

            val state = temporary.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(state.libraryUnavailable).isTrue()
            assertThat(temporary.hikeRepository.hikes.first()).isEmpty()
            assertThat(temporary.controller.settledStopDecision()?.step).isEqualTo(RecordingStopStep.END_EMPTY)
        } finally {
            temporary.end()
        }
    }

    /**
     * A recording that came back on a launch that cannot open the library may have a draft there,
     * holding photos or places this launch cannot read, so an empty Stop asks before discarding.
     */
    @Test
    fun anEmptyRecordingThatCameBackOnATemporaryLaunchAsksBeforeItIsDiscarded() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val first = launch(dispatcher, journalDir, LibraryStorage.Durable, clock)
        try {
            first.controller.start()
        } finally {
            first.end()
        }

        val temporary = launch(dispatcher, journalDir, TEMPORARY, clock)
        try {
            temporary.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(temporary.controller.state.value.isActive).isTrue()
            assertThat(temporary.controller.settledStopDecision()?.step)
                .isEqualTo(RecordingStopStep.CONFIRM_DISCARD)
        } finally {
            temporary.end()
        }
    }

    /**
     * A start never replaces a journal no launch has settled: a durable launch whose recovery has
     * not run yet saves the kept recording first, then starts the new one.
     */
    @Test
    fun aStartOnADurableLaunchSavesTheKeptRecordingBeforeBeginning() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val temporary = launch(dispatcher, journalDir, TEMPORARY, clock)
        val keptId = try {
            walkWithAPause(temporary)
            temporary.controller.stop(customName = null, offeredTitle = "Morning Hike")
            checkNotNull(temporary.controller.state.value.keptRecording).sessionId
        } finally {
            temporary.end()
        }

        val library = LocalFakeHikeRepository()
        val durable = launch(dispatcher, journalDir, LibraryStorage.Durable, clock, library)
        try {
            durable.controller.start()

            assertThat(library.getHike(HikeId(keptId))?.isRecording).isFalse()
            val newId = checkNotNull(durable.controller.state.value.sessionId)
            assertThat(newId).isNotEqualTo(keptId)
            assertThat(durable.journal.loadSession()?.metadata?.sessionId).isEqualTo(newId)
        } finally {
            durable.end()
        }
    }

    private suspend fun TestScope.assertKeptHikeMatchesNormalStop(customName: String?, offeredTitle: String?) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)

        val referenceLibrary = LocalFakeHikeRepository()
        val reference = launch(
            dispatcher,
            tempFolder.newFolder(),
            LibraryStorage.Durable,
            TestClock(),
            referenceLibrary,
            FakeRecordingStartTownSource(town = TOWN)
        )
        val normalStop = try {
            walkWithAPause(reference)
            reference.controller.stop(customName = customName, offeredTitle = offeredTitle).getOrThrow()
        } finally {
            reference.end()
        }

        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val temporary = launch(dispatcher, journalDir, TEMPORARY, clock, town = FakeRecordingStartTownSource(TOWN))
        val sessionId = try {
            walkWithAPause(temporary)
            val stop = temporary.controller.stop(customName = customName, offeredTitle = offeredTitle)
            val kept = stop.exceptionOrNull() as RecordingKeptException
            assertThat(temporary.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(temporary.controller.state.value.keptRecording).isEqualTo(KeptRecording(kept.sessionId))
            assertThat(temporary.controller.completedSave.value).isNull()
            assertThat(temporary.hikeRepository.hikes.first()).isEmpty()
            kept.sessionId
        } finally {
            temporary.end()
        }

        clock.advanceBy(Duration.ofDays(1))
        val library = LocalFakeHikeRepository()
        val silentTown = FakeRecordingStartTownSource(TOWN).apply { holdAnswers = true }
        val durable = launch(dispatcher, journalDir, LibraryStorage.Durable, clock, library, silentTown)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)
        } finally {
            durable.end()
        }

        val saved = checkNotNull(library.getHike(HikeId(sessionId)))
        assertThat(saved.title).contains(TOWN)
        // Everything a saved hike holds but its id, which every recording draws anew.
        assertThat(saved.copy(id = normalStop.id)).isEqualTo(normalStop)
        assertThat(library.lastFinalizedPrepared).isEqualTo(referenceLibrary.lastFinalizedPrepared)
        assertThat(library.lastFinalizedEndedAtEpochMillis).isEqualTo(referenceLibrary.lastFinalizedEndedAtEpochMillis)
        assertThat(library.hikes.first()).hasSize(1)
    }

    /** Start, two legs either side of a pause, and the clock moved on past the last point. */
    private suspend fun walkWithAPause(launch: Launch) {
        launch.controller.start()
        launch.emitFix(47.71842)
        launch.clock.advanceBy(Duration.ofSeconds(10))
        launch.emitFix(47.71900)
        launch.clock.advanceBy(Duration.ofSeconds(10))
        launch.emitFix(47.71960)
        launch.controller.pause()
        launch.clock.advanceBy(Duration.ofMinutes(3))
        launch.controller.resume()
        launch.emitFix(47.72100)
        launch.clock.advanceBy(Duration.ofSeconds(10))
        launch.emitFix(47.72160)
        launch.clock.advanceBy(Duration.ofSeconds(10))
        launch.emitFix(47.72220)
        launch.clock.advanceBy(Duration.ofSeconds(10))
    }

    /** A copy of the journal folder as the process would leave it now. */
    private fun snapshot(journalDir: File): File = tempFolder.newFolder().also { copy ->
        journalDir.copyRecursively(copy, overwrite = true)
    }

    private fun File.copyTo(name: String): File = File(tempFolder.root, "launch-$name").also { target ->
        target.deleteRecursively()
        copyRecursively(target, overwrite = true)
    }

    /** Every file the journal keeps, with its bytes, so a test sees any change at all. */
    private fun journalFiles(directory: File): Map<String, List<Byte>> = directory.walkTopDown()
        .filter { it.isFile }
        .associate { it.relativeTo(directory).path to it.readBytes().toList() }
        .also { files -> assertThat(files).containsKey(TrackJournal.JOURNAL_FILE_NAME) }

    @Suppress("LongParameterList")
    private fun launch(
        dispatcher: CoroutineDispatcher,
        journalDir: File,
        libraryStorage: LibraryStorage,
        clock: TestClock,
        hikeRepository: LocalFakeHikeRepository = LocalFakeHikeRepository(),
        town: FakeRecordingStartTownSource = FakeRecordingStartTownSource()
    ): Launch {
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val serviceBridge = LocalFakeServiceBridge()
        val locationFeed = LocalFakeLocationFeed()
        val journal = TrackJournal(journalDir, clock, dispatcher, flushScope = scope)
        val controller = DefaultRecordingController(
            clock = clock,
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
            serviceBridge = serviceBridge,
            hikeReminderController = DefaultHikeReminderController(
                notifier = LocalFakeHikeReminderNotifier(),
                userSettingsRepository = userSettingsRepository,
                clock = clock,
                applicationScope = scope
            ),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = town,
            defaultDispatcher = dispatcher,
            applicationScope = scope,
            libraryStorage = libraryStorage
        )
        return Launch(scope, clock, journal, hikeRepository, serviceBridge, locationFeed, controller)
    }

    private class Launch(
        val scope: CoroutineScope,
        val clock: TestClock,
        val journal: TrackJournal,
        val hikeRepository: LocalFakeHikeRepository,
        val serviceBridge: LocalFakeServiceBridge,
        val locationFeed: LocalFakeLocationFeed,
        val controller: DefaultRecordingController
    ) {
        suspend fun emitFix(latitude: Double) {
            locationFeed.emitFix(
                LocationFix(
                    latitude = latitude,
                    longitude = 12.83177,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 4.0,
                    elevationMeters = 540.0,
                    verticalAccuracyMeters = 3.0,
                    speedMps = 1.4
                )
            )
        }

        /** The process ends here, whatever it was doing. */
        fun end() = scope.cancel()
    }

    /** What the journal held at each step of the walk in [theProcessEndingAtAnyStepLosesNothingTheJournalHeld]. */
    private data class StepContents(val points: Int, val stopped: Boolean) {
        companion object {
            fun of(step: String): StepContents = when (step) {
                "started" -> StepContents(points = 0, stopped = false)
                "two points", "paused", "resumed" -> StepContents(points = 2, stopped = false)
                "four points" -> StepContents(points = 4, stopped = false)
                else -> StepContents(points = 4, stopped = true)
            }
        }
    }

    private companion object {
        val TEMPORARY = LibraryStorage { LibraryStorageState.TEMPORARY }
        const val TOWN = "Zermatt"
        const val TEMPORARY_RELAUNCHES = 3
    }
}
