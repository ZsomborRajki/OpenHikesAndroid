package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingStartHandoff
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
 * A journal holding a hike that is not in the library yet is never overwritten or deleted by
 * anything but its save or the hiker's own Discard: not by a recovery that fails, however often, and
 * not by any Start, whichever surface asks for it. A failed recovery leaves the journal byte for
 * byte as it was, says that a hike waits, and is tried again at the next launch, the next attempt to
 * start, and the hiker's Try again, until the save goes through once.
 *
 * Each [launchRecordingEngine] is a process, as in [DefaultRecordingControllerTemporaryLibraryTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@Suppress("TooManyFunctions")
class DefaultRecordingControllerKeptJournalTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * The review's sequence: the first launch that opens the library cannot write the kept hike's
     * draft (a full phone), and the hiker dismisses what the screen says and starts again.
     */
    @Test
    fun aRecoveryThatCannotWriteTheDraftKeepsTheJournalAndTheNextStartSavesItFirst() = runTest {
        val kept = keepAHike()
        val library = LocalFakeHikeRepository().apply { failingDraftClaims = 1 }
        val durable = launchRecordingEngine(dispatcher(), kept.journalDir, LibraryStorage.Durable, kept.clock, library)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)

            val waiting = durable.controller.state.value
            assertThat(waiting.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(waiting.failure).isNull()
            assertThat(waiting.keptRecording?.sessionId).isEqualTo(kept.sessionId)
            assertThat(waiting.keptRecording?.waitsFor).isEqualTo(KeptRecordingWait.SAVE_RETRY)
            assertThat(waiting.keptRecording?.summary?.name).isEqualTo(HIKE_NAME)
            assertThat(journalFiles(kept.journalDir)).isEqualTo(kept.files)
            assertThat(durable.controller.hasUnsettledRecording()).isTrue()

            durable.controller.dismissFailure()
            durable.controller.start()

            assertThat(library.getHike(HikeId(kept.sessionId))?.displayTitle).isEqualTo(HIKE_NAME)
            assertThat(library.getHike(HikeId(kept.sessionId))?.isRecording).isFalse()
            val newId = checkNotNull(durable.controller.state.value.sessionId)
            assertThat(newId).isNotEqualTo(kept.sessionId)
            assertThat(durable.journal.loadSession()?.metadata?.sessionId).isEqualTo(newId)
        } finally {
            durable.end()
        }
    }

    /**
     * Each way back to a kept hike retries its save: the next launch, a start, the permission answer
     * that would let one through, and the hiker's Try again. Failing three times changes nothing;
     * the fourth saves it once.
     */
    @Test
    fun aRecoveryThatFailsThreeTimesThenSucceedsSavesOneCompleteHike() = runTest {
        val kept = keepAHike()
        val library = LocalFakeHikeRepository().apply { failingDraftClaims = FAILED_ATTEMPTS }
        val attempts = listOf<suspend (RecordingEngineLaunch) -> Unit>(
            { it.controller.recoverOpenSession(automaticallyResume = true) },
            { it.controller.start() },
            { it.controller.onPermissionResult(grantedFine = true) },
            { it.controller.recoverOpenSession(automaticallyResume = true) }
        )

        attempts.forEachIndexed { attempt, tryToSave ->
            val durable = launchRecordingEngine(
                dispatcher(),
                kept.journalDir,
                LibraryStorage.Durable,
                kept.clock,
                library
            )
            try {
                tryToSave(durable)
                if (attempt < FAILED_ATTEMPTS) {
                    assertWithMessage("attempt $attempt").that(journalFiles(kept.journalDir)).isEqualTo(kept.files)
                    assertWithMessage("attempt $attempt").that(durable.controller.state.value.keptRecording?.sessionId)
                        .isEqualTo(kept.sessionId)
                    assertWithMessage("attempt $attempt").that(durable.serviceBridge.ensureStartedCount).isEqualTo(0)
                    assertWithMessage("attempt $attempt").that(library.hikes.first()).isEmpty()
                }
            } finally {
                durable.end()
            }
        }

        val saved = library.hikes.first().single()
        assertThat(saved.displayTitle).isEqualTo(HIKE_NAME)
        assertThat(library.finalizeCount).isEqualTo(1)
        // Every fix, either side of the pause.
        assertThat(library.lastFinalizedPrepared?.route).hasSize(WALK_POINTS)
    }

    /**
     * While a kept hike waits, no surface starts a recording over it: the recording screen and the
     * map's Record (both a start), the tile and a launcher shortcut (the hand-off), a background trail
     * arrival (which asks whether a recording waits), and the watch, which can only pause, resume or
     * stop a recording and finds none.
     */
    @Test
    fun noStartFromAnySurfaceReplacesAHikeWhoseSaveKeepsFailing() = runTest {
        val kept = keepAHike()
        val library = LocalFakeHikeRepository().apply { failingDraftClaims = Int.MAX_VALUE }
        val durable = launchRecordingEngine(dispatcher(), kept.journalDir, LibraryStorage.Durable, kept.clock, library)
        try {
            val coordinator = QuickSettingsRecordingCoordinator(
                recordingController = durable.controller,
                trailWalkController = NoWalk(),
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production)
            )
            assertThat(durable.controller.hasUnsettledRecording()).isTrue()
            assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)
            durable.controller.start()
            durable.controller.onPermissionResult(grantedFine = true)
            assertThat(coordinator.toggleRecording()).isEqualTo(QuickSettingsToggleOutcome.NeedsForegroundStart)
            assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)
            // What the watch can ask of the phone, as the watch mirror asks it.
            assertThat(WatchRecordingAction.entries)
                .containsExactly(WatchRecordingAction.PAUSE, WatchRecordingAction.RESUME, WatchRecordingAction.STOP)
            durable.controller.pause(expectedSessionId = kept.sessionId)
            durable.controller.resume(expectedSessionId = kept.sessionId)
            assertThat(coordinator.stopActiveRecording(expectedSessionId = kept.sessionId))
                .isEqualTo(QuickSettingsToggleOutcome.BusyFinishing)
            assertThat(durable.controller.hasUnsettledRecording()).isTrue()

            val state = durable.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(state.keptRecording?.sessionId).isEqualTo(kept.sessionId)
            assertThat(durable.serviceBridge.ensureStartedCount).isEqualTo(0)
            assertThat(journalFiles(kept.journalDir)).isEqualTo(kept.files)
            assertThat(library.hikes.first()).isEmpty()
        } finally {
            durable.end()
        }
    }

    /** A journal that cannot be read now may be readable later: it waits for the hiker's discard. */
    @Test
    fun aJournalThatCannotBeReadIsKeptUntilTheHikerDiscardsIt() = runTest {
        val kept = keepAHike()
        File(kept.journalDir, TrackJournal.JOURNAL_FILE_NAME).writeBytes(byteArrayOf(1, 2, 3))
        val unreadable = journalFiles(kept.journalDir)
        val library = LocalFakeHikeRepository()
        val durable = launchRecordingEngine(dispatcher(), kept.journalDir, LibraryStorage.Durable, kept.clock, library)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)
            durable.controller.start()

            val waiting = durable.controller.state.value.keptRecording
            assertThat(waiting).isEqualTo(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))
            assertThat(durable.controller.state.value.sessionId).isNull()
            assertThat(journalFiles(kept.journalDir)).isEqualTo(unreadable)
            assertThat(durable.controller.exportKeptRecording().isFailure).isTrue()

            assertThat(durable.controller.discardKeptRecording(expectedSessionId = null)).isTrue()

            assertThat(kept.journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
            durable.controller.start()
            assertThat(durable.controller.state.value.isActive).isTrue()
        } finally {
            durable.end()
        }
    }

    /**
     * Sharing a kept hike gives the file its save will make, and keeps it: the next launch that can
     * open the library still saves it, and the saved hike exports the same file.
     */
    @Test
    fun sharingAKeptHikeGivesTheFileItsSaveExportsAndKeepsIt() = runTest {
        val kept = keepAHike()
        val temporary = launchRecordingEngine(dispatcher(), kept.journalDir, TEMPORARY_LIBRARY, kept.clock)
        val shared = try {
            temporary.controller.recoverOpenSession(automaticallyResume = true)
            temporary.controller.exportKeptRecording().getOrThrow()
        } finally {
            temporary.end()
        }
        assertThat(journalFiles(kept.journalDir)).isEqualTo(kept.files)
        assertThat(shared.xml).contains("<name>$HIKE_NAME</name>")
        // The pause is a break between track segments, as in a saved hike's file.
        assertThat(Regex("<trkseg>").findAll(shared.xml).count()).isEqualTo(2)

        val library = LocalFakeHikeRepository()
        val durable = launchRecordingEngine(dispatcher(), kept.journalDir, LibraryStorage.Durable, kept.clock, library)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)
        } finally {
            durable.end()
        }
        assertThat(library.getHike(HikeId(kept.sessionId))?.displayTitle).isEqualTo(HIKE_NAME)
        assertThat(library.lastFinalizedPrepared?.route?.size).isEqualTo(WALK_POINTS)
    }

    @Test
    fun discardingAKeptHikeDeletesOnlyThatHikeAndLetsRecordingStartAgain() = runTest {
        val kept = keepAHike()
        val temporary = launchRecordingEngine(dispatcher(), kept.journalDir, TEMPORARY_LIBRARY, kept.clock)
        try {
            temporary.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(temporary.controller.discardKeptRecording(expectedSessionId = "another-hike")).isFalse()
            assertThat(journalFiles(kept.journalDir)).isEqualTo(kept.files)

            assertThat(temporary.controller.discardKeptRecording(expectedSessionId = kept.sessionId)).isTrue()
            assertThat(temporary.controller.state.value.keptRecording).isNull()
            assertThat(kept.journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
            assertThat(temporary.controller.hasUnsettledRecording()).isFalse()

            temporary.controller.start()
            val started = temporary.controller.state.value
            assertThat(started.phase).isEqualTo(RecordingPhase.WAITING_FOR_FIX)
            assertThat(started.sessionId).isNotEqualTo(kept.sessionId)
            // Recording now, there is no kept hike to discard.
            assertThat(temporary.controller.discardKeptRecording(expectedSessionId = kept.sessionId)).isFalse()
            assertThat(temporary.controller.exportKeptRecording().isFailure).isTrue()
        } finally {
            temporary.end()
        }
    }

    /**
     * A journal stopped with too little in it to save comes back as a Stop leaves such a recording,
     * too short, for the hiker to discard: on a launch that cannot open the library as on any other,
     * never as a kept hike that a later save would refuse.
     */
    @Test
    fun aStoppedJournalTooShortToSaveIsNeverKept() = runTest {
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        writeStoppedJournal(journalDir, clock, points = 1)

        val temporary = launchRecordingEngine(dispatcher(), journalDir, TEMPORARY_LIBRARY, clock)
        try {
            temporary.controller.recoverOpenSession(automaticallyResume = true)

            val state = temporary.controller.state.value
            assertThat(state.keptRecording).isNull()
            assertThat(state.phase).isEqualTo(RecordingPhase.FAILED)
            assertThat(state.failure).isEqualTo(RecordingFailure.TooShort)

            assertThat(temporary.controller.discardSession(checkNotNull(state.sessionId))).isTrue()
            assertThat(temporary.controller.hasUnsettledRecording()).isFalse()
            temporary.controller.start()
            assertThat(temporary.controller.state.value.isActive).isTrue()
        } finally {
            temporary.end()
        }
    }

    /**
     * A hike saved once whose journal could not then be deleted is let go of by the next launch, never
     * saved again: not over the hiker's deletion of it, and not as a second hike.
     */
    @Test
    fun aJournalWhoseHikeWasSavedIsNeverSavedAgainOverTheHikersDeletion() = runTest {
        val kept = keepAHike()
        val library = LocalFakeHikeRepository()
        val durable = launchRecordingEngine(dispatcher(), kept.journalDir, LibraryStorage.Durable, kept.clock, library)
        try {
            durable.controller.recoverOpenSession(automaticallyResume = true)
        } finally {
            durable.end()
        }
        assertThat(library.finalizeCount).isEqualTo(1)
        // The save marked the journal and then failed to delete it, so it is still on disk.
        kept.files.writeTo(kept.journalDir)
        TrackJournal(kept.journalDir, kept.clock, dispatcher()).markSaved(kept.sessionId)
        library.replaceHikeForTest(HikeId(kept.sessionId)) { null }

        val next = launchRecordingEngine(dispatcher(), kept.journalDir, LibraryStorage.Durable, kept.clock, library)
        try {
            assertThat(next.controller.hasUnsettledRecording()).isFalse()
            next.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(library.hikes.first()).isEmpty()
            assertThat(library.finalizeCount).isEqualTo(1)
            assertThat(next.controller.state.value.keptRecording).isNull()
            assertThat(kept.journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
        } finally {
            next.end()
        }
    }

    @Test
    fun eachMissingJournalFilePreservesRemainingFileAndDraftWithPhotoUntilRestored() = runTest {
        for (missingFileName in listOf(TrackJournal.METADATA_FILE_NAME, TrackJournal.JOURNAL_FILE_NAME)) {
            val journalDir = tempFolder.newFolder("incomplete-$missingFileName")
            val clock = TestClock()
            val library = LocalFakeHikeRepository()
            val sessionId = recordActiveWalkWithPhoto(journalDir, clock, library)
            val fullFiles = journalFiles(journalDir)

            assertThat(File(journalDir, missingFileName).delete()).isTrue()
            val incompleteFiles = journalFilesMap(journalDir)
            assertThat(incompleteFiles).hasSize(1)

            for (storage in listOf(TEMPORARY_LIBRARY, LibraryStorage.Durable)) {
                assertIncompleteJournalBlockedAcrossStarts(
                    journalDir = journalDir,
                    storage = storage,
                    clock = clock,
                    library = library,
                    sessionId = sessionId,
                    expectedFiles = incompleteFiles,
                    context = "$missingFileName / $storage"
                )
            }

            fullFiles.writeTo(journalDir)
            val recovered = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
            try {
                recovered.controller.recoverOpenSession(automaticallyResume = true)
                assertThat(recovered.controller.state.value.keptRecording).isNull()
                assertThat(recovered.controller.state.value.sessionId).isEqualTo(sessionId)
                assertThat(recovered.controller.state.value.isActive).isTrue()

                val saved = recovered.controller.stop(
                    customName = HIKE_NAME,
                    offeredTitle = "Morning Hike"
                ).getOrThrow()
                assertThat(saved.id).isEqualTo(HikeId(sessionId))
                assertThat(saved.photos).hasSize(1)
                assertThat(library.lastFinalizedPrepared?.route).hasSize(WALK_POINTS)
            } finally {
                recovered.end()
            }
        }
    }

    @Test
    fun explicitDiscardOfIncompleteJournalCleansUpDraftAndAllowsFreshStart() = runTest {
        for (missingFileName in listOf(TrackJournal.METADATA_FILE_NAME, TrackJournal.JOURNAL_FILE_NAME)) {
            val journalDir = tempFolder.newFolder("discard-incomplete-$missingFileName")
            val clock = TestClock()
            val library = LocalFakeHikeRepository()
            val sessionId = recordActiveWalkWithPhoto(journalDir, clock, library)

            assertThat(File(journalDir, missingFileName).delete()).isTrue()

            val relaunched = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
            try {
                relaunched.controller.recoverOpenSession(automaticallyResume = true)
                assertThat(relaunched.controller.state.value.keptRecording)
                    .isEqualTo(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))
                assertThat(library.getHike(HikeId(sessionId))?.photos).hasSize(1)

                assertThat(relaunched.controller.discardKeptRecording(expectedSessionId = null)).isTrue()
                assertThat(relaunched.controller.state.value.keptRecording).isNull()
                assertThat(journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
                assertThat(relaunched.controller.hasUnsettledRecording()).isFalse()
                assertThat(library.getHike(HikeId(sessionId))).isNull()

                relaunched.controller.start()
                val started = relaunched.controller.state.value
                assertThat(started.isActive).isTrue()
                assertThat(started.sessionId).isNotEqualTo(sessionId)
            } finally {
                relaunched.end()
            }
        }
    }

    @Test
    fun trulyEmptyJournalSweepsOwnedOrphanedDraftAndAllowsStart() = runTest {
        val journalDir = tempFolder.newFolder("truly-empty")
        val clock = TestClock()
        val library = LocalFakeHikeRepository()
        val orphanId = HikeId("00000000-0000-0000-0000-000000000099")
        library.createOrClaimRecordingDraft(orphanId, clock.now().toEpochMilli(), "Orphan").getOrThrow()
        library.addCameraPhoto(
            hikeId = orphanId,
            rawBytes = byteArrayOf(7, 8, 9),
            capturedAtEpochMillis = clock.now().toEpochMilli(),
            coordinate = null,
            placeId = null,
            saveToSystemLibrary = false
        ).getOrThrow()

        val launch = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
        try {
            assertThat(launch.controller.hasUnsettledRecording()).isFalse()
            launch.controller.recoverOpenSession(automaticallyResume = true)

            assertThat(launch.controller.state.value.keptRecording).isNull()
            assertThat(library.getHike(orphanId)).isNull()

            launch.controller.start()
            assertThat(launch.controller.state.value.isActive).isTrue()
        } finally {
            launch.end()
        }
    }

    @Test
    fun provenSavedAndDiscardedAndStartingMetadataRemnantsDoNotResurrect() = runTest {
        val clock = TestClock()
        val library = LocalFakeHikeRepository()

        val savedDir = tempFolder.newFolder("saved-meta-only")
        val savedJournal = TrackJournal(savedDir, clock, dispatcher())
        savedJournal.start(sessionId = "saved-1", startedAtEpochMillis = clock.now().toEpochMilli())
        savedJournal.close()
        savedJournal.markSaved("saved-1")
        assertThat(savedJournal.journalFile.delete()).isTrue()
        assertSettledRemnantCleansUpWithoutResurrecting(savedDir, clock, library)

        val discardedDir = tempFolder.newFolder("discarded-meta-only")
        val discardedId = "discarded-1"
        library.createOrClaimRecordingDraft(HikeId(discardedId), clock.now().toEpochMilli(), "Discarded").getOrThrow()
        writeMetadataJson(discardedDir, discardedId, clock.now().toEpochMilli(), "\"discardedAtEpochMillis\": 1")
        assertSettledRemnantCleansUpWithoutResurrecting(discardedDir, clock, library)
        assertThat(library.getHike(HikeId(discardedId))).isNull()

        val startingDir = tempFolder.newFolder("starting-meta-only")
        writeMetadataJson(startingDir, "starting-1", clock.now().toEpochMilli(), "\"isStarting\": true")
        assertSettledRemnantCleansUpWithoutResurrecting(startingDir, clock, library, verifyFreshStart = true)
    }

    private suspend fun TestScope.recordActiveWalkWithPhoto(
        journalDir: File,
        clock: TestClock,
        library: LocalFakeHikeRepository
    ): String {
        val first = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
        return try {
            first.walkWithAPause()
            val activeId = checkNotNull(first.controller.state.value.sessionId)
            first.controller.flushJournal()
            library.addCameraPhoto(
                hikeId = HikeId(activeId),
                rawBytes = byteArrayOf(1, 2, 3),
                capturedAtEpochMillis = clock.now().toEpochMilli(),
                coordinate = null,
                placeId = null,
                saveToSystemLibrary = false
            ).getOrThrow()
            activeId
        } finally {
            first.end()
        }
    }

    @Suppress("LongParameterList")
    private suspend fun TestScope.assertIncompleteJournalBlockedAcrossStarts(
        journalDir: File,
        storage: LibraryStorage,
        clock: TestClock,
        library: LocalFakeHikeRepository,
        sessionId: String,
        expectedFiles: Map<String, List<Byte>>,
        context: String
    ) {
        val relaunched = launchRecordingEngine(dispatcher(), journalDir, storage, clock, library)
        try {
            val coordinator = QuickSettingsRecordingCoordinator(
                recordingController = relaunched.controller,
                trailWalkController = NoWalk(),
                launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production)
            )
            assertWithMessage(context).that(relaunched.controller.hasUnsettledRecording()).isTrue()
            assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)
            relaunched.controller.start()
            relaunched.controller.onPermissionResult(grantedFine = true)
            assertThat(coordinator.toggleRecording()).isEqualTo(QuickSettingsToggleOutcome.NeedsForegroundStart)
            assertThat(coordinator.foregroundStartHandoff()).isEqualTo(RecordingStartHandoff.SHOW_RECORDING)

            val state = relaunched.controller.state.value
            assertThat(state.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(state.sessionId).isNull()
            assertThat(state.keptRecording)
                .isEqualTo(KeptRecording(sessionId = null, waitsFor = KeptRecordingWait.SAVE_RETRY))
            assertThat(relaunched.serviceBridge.ensureStartedCount).isEqualTo(0)
            assertThat(journalFilesMap(journalDir)).isEqualTo(expectedFiles)
            val draft = checkNotNull(library.getHike(HikeId(sessionId)))
            assertThat(draft.isRecording).isTrue()
            assertThat(draft.photos).hasSize(1)
        } finally {
            relaunched.end()
        }
    }

    private suspend fun TestScope.assertSettledRemnantCleansUpWithoutResurrecting(
        journalDir: File,
        clock: TestClock,
        library: LocalFakeHikeRepository,
        verifyFreshStart: Boolean = false
    ) {
        val launch = launchRecordingEngine(dispatcher(), journalDir, LibraryStorage.Durable, clock, library)
        try {
            assertThat(launch.controller.hasUnsettledRecording()).isFalse()
            launch.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(launch.controller.state.value.keptRecording).isNull()
            assertThat(journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
            assertThat(library.hikes.first()).isEmpty()
            if (verifyFreshStart) {
                launch.controller.start()
                assertThat(launch.controller.state.value.isActive).isTrue()
            }
        } finally {
            launch.end()
        }
    }

    private fun writeMetadataJson(dir: File, sessionId: String, nowMillis: Long, extraField: String) {
        File(dir, TrackJournal.METADATA_FILE_NAME).writeText(
            """
            {
              "sessionId": "$sessionId",
              "startedAtEpochMillis": $nowMillis,
              "lastUpdatedAtEpochMillis": $nowMillis,
              $extraField
            }
            """.trimIndent()
        )
    }

    /** A hike recorded and stopped on a launch that could not open the library, as its journal holds it. */
    private suspend fun TestScope.keepAHike(): KeptJournal {
        val journalDir = tempFolder.newFolder()
        val clock = TestClock()
        val temporary = launchRecordingEngine(dispatcher(), journalDir, TEMPORARY_LIBRARY, clock)
        val sessionId = try {
            temporary.walkWithAPause()
            val stop = temporary.controller.stop(customName = HIKE_NAME, offeredTitle = "Morning Hike")
            (stop.exceptionOrNull() as RecordingKeptException).sessionId
        } finally {
            temporary.end()
        }
        clock.advanceBy(Duration.ofHours(1))
        return KeptJournal(journalDir, clock, sessionId, journalFiles(journalDir))
    }

    private suspend fun TestScope.writeStoppedJournal(journalDir: File, clock: TestClock, points: Int) {
        val journal = TrackJournal(journalDir, clock, dispatcher())
        val startedAt = clock.now().toEpochMilli()
        journal.start(sessionId = SHORT_SESSION_ID, startedAtEpochMillis = startedAt, title = "Morning Hike")
        repeat(points) { index ->
            journal.append(
                RecordingPoint(
                    latitude = 47.71842 + index * 0.0005,
                    longitude = 12.83177,
                    timestampEpochMillis = startedAt + index * 10_000L,
                    horizontalAccuracyMeters = 4.0
                )
            )
        }
        clock.advanceBy(Duration.ofMinutes(1))
        journal.finish(atEpochMillis = clock.now().toEpochMilli())
    }

    private fun TestScope.dispatcher() = UnconfinedTestDispatcher(testScheduler)

    /** Every file the journal keeps, with its bytes, so a test sees any change at all. */
    private fun journalFiles(directory: File): Map<String, List<Byte>> = journalFilesMap(directory)
        .also { files -> assertThat(files).containsKey(TrackJournal.JOURNAL_FILE_NAME) }

    private fun journalFilesMap(directory: File): Map<String, List<Byte>> = directory.walkTopDown()
        .filter { it.isFile }
        .associate { it.relativeTo(directory).path to it.readBytes().toList() }

    private fun Map<String, List<Byte>>.writeTo(directory: File) = forEach { (path, bytes) ->
        File(directory, path).apply { parentFile?.mkdirs() }.writeBytes(bytes.toByteArray())
    }

    private class KeptJournal(
        val journalDir: File,
        val clock: TestClock,
        val sessionId: String,
        val files: Map<String, List<Byte>>
    )

    /** No trail walk, ever: these tests are about the recording a Start would replace. */
    private class NoWalk : TrailWalkController {
        override val sessionState = MutableStateFlow(TrailWalkSessionState())
        override val progressState: StateFlow<TrailWalkProgressState> = MutableStateFlow(TrailWalkProgressState())
        override fun activeSeconds(): Double = 0.0
        override suspend fun restoreAtLaunch() = Unit
        override fun attachForegroundHike(hike: Hike, profile: RouteProfile) = Unit
        override fun detachForegroundHike(hikeId: HikeId) = Unit
        override suspend fun startByHand(hikeId: HikeId): Boolean = false
        override suspend fun pause(): Boolean = false
        override suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun resume(): Boolean = false
        override suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange = TrailWalkPhaseChange.STALE
        override suspend fun endWalk(expectedWalk: AskedWalkKey?): TrailWalkEnd = TrailWalkEnd.Discarded
        override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean): Boolean = true
        override fun onHikeDeleted(hikeId: HikeId) = Unit
        override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>) = Unit
        override fun dismissStartNotice() = Unit
        override fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey?) = Unit
        override fun consumeLastEndedWalk() = Unit
        override fun onLocationPermissionDenied(hasCoarse: Boolean) = Unit
        override fun dismissPermissionIssue() = Unit
        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = true
        override fun onAppForegrounded() = Unit
    }

    private companion object {
        const val HIKE_NAME = "Ridge Loop"
        const val SHORT_SESSION_ID = "00000000-0000-0000-0000-000000000001"
        const val FAILED_ATTEMPTS = 3
        const val WALK_POINTS = 6
    }
}
