package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.InterruptedBackupFile.Fate
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A backup or restore whose process ends. [endProcess] leaves the first repository suspended for
 * good in the middle of its work, and a second one over the same files is the next launch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryBackupInterruptionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val phones = mutableListOf<BackupTestPhone>()
    private val fileIo = InMemoryLibraryArchiveFileIo()
    private val clock = TestClock(1_780_000_000_000L)
    private val record = File(context.noBackupFilesDir, LibraryTransferJournal.FILE_NAME)

    @After
    fun tearDown() {
        phones.forEach(BackupTestPhone::close)
    }

    @Test
    fun theNextLaunchRemovesACutOffBackupAndSaysSoUntilTheHikerDismissesIt() = runTest {
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        endProcess(ProcessEnd(afterBytes = CUT_OFF_BYTES))
        assertThat(fileIo.documents.getValue(BACKUP_URI)).hasLength(CUT_OFF_BYTES)
        assertThat(fileIo.accessKept).containsExactly(BACKUP_URI)

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.REMOVED))
        assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
        assertThat(fileIo.accessKept).isEmpty()

        // That launch ended before the hiker read it.
        val next = launchApp()
        assertThat(next.outcomeAtLaunch()).isEqualTo(interrupted(Fate.REMOVED))
        next.backup.dismissOutcome()
        runCurrent()

        assertThat(next.backup.state.value).isEqualTo(LibraryBackupState.Idle)
        assertSaysNothingAtLaunch()
    }

    @Test
    fun anOlderBackupIsKeptWhenTheProcessEndsBeforeTheNewOneIsWhole() = runTest {
        val older = backUpEarlier()
        endProcess(ProcessEnd(afterBytes = null))

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.OLDER_FILE_KEPT))

        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)
        assertThat(context.cacheDir.resolve("library_backup.zip").exists()).isFalse()
    }

    @Test
    fun anOlderBackupLostWhileTheNewOneIsCopiedOverItIsSaidToBeGone() = runTest {
        backUpEarlier()
        endProcess(ProcessEnd(afterBytes = CUT_OFF_BYTES))

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.OLDER_FILE_LOST))

        assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
    }

    /** Opening a document empties it a moment before the record can say that it was opened. */
    @Test
    fun anOlderBackupEmptiedJustBeforeTheRecordSaidSoIsStillSaidToBeGone() = runTest {
        backUpEarlier()
        endProcess(ProcessEnd(afterBytes = null))
        fileIo.documents[BACKUP_URI] = ByteArray(0)

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.OLDER_FILE_LOST))

        assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
    }

    @Test
    fun anOlderBackupItsProviderKeptWhenTheUploadBrokeOffStays() = runTest {
        val older = backUpEarlier()
        endProcess(ProcessEnd(afterBytes = CUT_OFF_BYTES))
        fileIo.documents[BACKUP_URI] = older

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.OLDER_FILE_KEPT))

        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)
    }

    @Test
    fun aCutOffFileItsProviderKeepsIsNamedForTheHikerToDelete() = runTest {
        endProcess(ProcessEnd(afterBytes = CUT_OFF_BYTES))
        fileIo.undeletable.add(BACKUP_URI)

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(
            LibraryBackupOutcome.Interrupted(InterruptedBackupFile(FILE_NAME, Fate.LEFT_BEHIND))
        )
    }

    @Test
    fun aFileThatCannotBeReadIsNeverDeletedBecauseItMayBeWhole() = runTest {
        endProcess(ProcessEnd(afterBytes = Int.MAX_VALUE))
        fileIo.unreadable.add(BACKUP_URI)

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.LEFT_BEHIND))

        assertThat(fileIo.deleted).isEmpty()
    }

    @Test
    fun aBackupWrittenToItsEndJustBeforeTheProcessEndedIsKeptWithoutAWord() = runTest {
        endProcess(ProcessEnd(afterBytes = Int.MAX_VALUE))
        val whole = fileIo.documents.getValue(BACKUP_URI)

        assertSaysNothingAtLaunch()

        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(whole)
        assertThat(launchApp().backup.restore(BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.Restored::class.java)
    }

    @Test
    fun aLaunchOnTemporaryStorageLeavesTheCutOffFileAndItsRecordForALaterOne() = runTest {
        endProcess(ProcessEnd(afterBytes = CUT_OFF_BYTES))
        val recorded = record.readText()

        val temporary = launchApp(LibraryStorage { LibraryStorageState.TEMPORARY })
        temporary.backup.checkUnfinished()
        runCurrent()
        temporary.backup.startBackup(OTHER_URI)
        assertThat(temporary.backup.finishedOutcome()).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.LIBRARY_UNAVAILABLE)
        )

        assertThat(fileIo.documents.getValue(BACKUP_URI)).hasLength(CUT_OFF_BYTES)
        assertThat(record.readText()).isEqualTo(recorded)
        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.REMOVED))
    }

    /** Its record would be overwritten, and the cut-off file with it forgotten. */
    @Test
    fun aNewBackupDoesNotStartOverAnInterruptionTheHikerHasNotBeenToldOf() = runTest {
        endProcess(ProcessEnd(afterBytes = CUT_OFF_BYTES))
        fileIo.documents[OTHER_URI] = ByteArray(0)

        val next = launchApp()
        next.backup.startBackup(OTHER_URI)

        assertThat(next.backup.finishedOutcome()).isEqualTo(interrupted(Fate.REMOVED))
        assertThat(fileIo.documents).isEmpty()
        next.backup.dismissOutcome()
        runCurrent()
        next.backup.startBackup(OTHER_URI)
        assertThat(next.backup.finishedOutcome()).isInstanceOf(LibraryBackupOutcome.BackedUp::class.java)
    }

    @Test
    fun aRestoreThatDidNotFinishIsSaidAndItsStagedCopyRemoved() = runTest {
        backUpEarlier()
        val ended = launchApp()
        val end = ProcessEnd(afterBytes = null)
        fileIo.processEnd = end
        ended.backup.startRestore(BACKUP_URI)
        end.reached.await()
        fileIo.processEnd = null
        val staged = context.cacheDir.resolve("library_restore").apply { resolve("left").mkdirs() }

        val next = launchApp()

        assertThat(next.outcomeAtLaunch()).isEqualTo(LibraryBackupOutcome.Interrupted(backupFile = null))
        assertThat(staged.exists()).isFalse()
    }

    @Test
    fun aFinishedBackupOrRestoreLeavesNoRecordAndNoAccess() = runTest {
        val phone = launchApp()
        phone.importHike()
        phone.backup.startBackup(BACKUP_URI)
        assertThat(phone.backup.finishedOutcome()).isInstanceOf(LibraryBackupOutcome.BackedUp::class.java)
        assertThat(record.exists()).isFalse()
        assertThat(fileIo.accessKept).isEmpty()

        phone.backup.startRestore(BACKUP_URI)
        assertThat(phone.backup.finishedOutcome()).isInstanceOf(LibraryBackupOutcome.Restored::class.java)
        assertThat(record.exists()).isFalse()
        assertSaysNothingAtLaunch()
    }

    @Test
    fun aPhoneWithoutRoomForASecondCopyWritesStraightIntoTheOlderBackup() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        phone.backup.backupWriter.freeBytes = { 0L }
        // Written straight into the document, a failure takes the older backup with it.
        fileIo.failWritesAfterBytes = CUT_OFF_BYTES

        phone.backup.startBackup(BACKUP_URI)
        phone.backup.finishedOutcome()
        assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)

        fileIo.failWritesAfterBytes = null
        fileIo.documents[BACKUP_URI] = older
        phone.backup.dismissOutcome()
        phone.backup.startBackup(BACKUP_URI)
        assertThat(
            phone.backup.finishedOutcome()
        ).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 0))
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isNotEqualTo(older)
    }

    /** Backs a hike up to [BACKUP_URI] and lets the process end at [end]. */
    private suspend fun TestScope.endProcess(end: ProcessEnd) {
        val phone = launchApp()
        phone.importHike()
        fileIo.processEnd = end
        assertThat(phone.backup.startBackup(BACKUP_URI)).isTrue()
        end.reached.await()
        fileIo.processEnd = null
    }

    /** An older, whole backup at [BACKUP_URI], made a day before anything else. */
    private suspend fun TestScope.backUpEarlier(): ByteArray {
        val phone = launchApp()
        phone.importHike()
        phone.backup.startBackup(BACKUP_URI)
        phone.backup.finishedOutcome()
        clock.advanceBy(Duration.ofDays(1))
        return fileIo.documents.getValue(BACKUP_URI)
    }

    private suspend fun TestScope.assertSaysNothingAtLaunch() {
        val phone = launchApp()
        phone.backup.checkUnfinished()
        runCurrent()
        assertThat(phone.backup.state.value).isEqualTo(LibraryBackupState.Idle)
        assertThat(record.exists()).isFalse()
    }

    private suspend fun BackupTestPhone.outcomeAtLaunch(): LibraryBackupOutcome {
        backup.checkUnfinished()
        return backup.finishedOutcome()
    }

    private suspend fun LibraryBackupRepository.finishedOutcome(): LibraryBackupOutcome =
        (state.first { it is LibraryBackupState.Finished } as LibraryBackupState.Finished).outcome

    private suspend fun BackupTestPhone.importHike() {
        repository.importGpxBytes(TestFixtures.thumseeLoopFastGpxBytes(), "Only.gpx")
    }

    private fun TestScope.launchApp(libraryStorage: LibraryStorage = LibraryStorage.Durable) = BackupTestPhone(
        context,
        StandardTestDispatcher(testScheduler),
        fileIo,
        backgroundScope,
        libraryStorage,
        clock
    ).also(phones::add)

    private fun interrupted(fate: Fate) =
        LibraryBackupOutcome.Interrupted(InterruptedBackupFile(name = FILE_NAME, fate = fate))

    private companion object {
        const val FILE_NAME = "OpenHikes Library 2026-12-14.zip"
        const val BACKUP_URI = "content://picked/$FILE_NAME"
        const val OTHER_URI = "content://picked/Other.zip"
        const val CUT_OFF_BYTES = 500
    }
}
