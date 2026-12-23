package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.ProcessEnd.Moment
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.InterruptedBackupFile.Fate
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.time.Duration
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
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
        endProcess(Moment.WRITING)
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

    /** Also while a slow provider is still asked about the file, which the save dialog has made by then. */
    @Test
    fun theFileMadeForABackupThatWroteNothingIsRemoved() = runTest {
        for (moment in listOf(Moment.ASKING, Moment.OPENING, Moment.OPENED)) {
            fileIo.documents[BACKUP_URI] = ByteArray(0)
            endProcess(moment)

            val next = launchApp()
            assertThat(next.outcomeAtLaunch()).isEqualTo(interrupted(Fate.REMOVED))
            assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
            next.backup.dismissOutcome()
            runCurrent()
        }
    }

    @Test
    fun anOlderBackupIsKeptWhenTheProcessEndsBeforeItIsOpened() = runTest {
        val older = backUpEarlier()
        for (moment in listOf(Moment.ASKING, Moment.OPENING)) {
            endProcess(moment)

            val next = launchApp()
            assertThat(next.outcomeAtLaunch()).isEqualTo(interrupted(Fate.OLDER_FILE_KEPT))
            assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)
            assertThat(context.cacheDir.resolve("library_backup.zip").exists()).isFalse()
            next.backup.dismissOutcome()
            runCurrent()
        }
        assertThat(launchApp().backup.restore(BACKUP_URI)).isEqualTo(RESTORED_ONE)
    }

    /** Emptied, or partly written over: the document was the hiker's before it was the backup's. */
    @Test
    fun aFileThatHeldSomethingBeforeIsNamedAndNeverRemovedOnceItWasOpened() = runTest {
        for (moment in listOf(Moment.OPENED, Moment.WRITING)) {
            backUpEarlier()
            endProcess(moment)

            val next = launchApp()
            assertThat(next.outcomeAtLaunch()).isEqualTo(interrupted(Fate.MAY_BE_INCOMPLETE))
            assertThat(fileIo.documents).containsKey(BACKUP_URI)
            next.backup.dismissOutcome()
            runCurrent()
        }
        assertThat(fileIo.deleted).isEmpty()
    }

    /**
     * A cloud provider can go back to the older file when an upload breaks off: as the app wrote it,
     * zipped again under a folder, or made by a phone whose clock runs ahead of this one's.
     */
    @Test
    fun anOlderBackupItsProviderWentBackToIsNeverTakenForTheNewOne() = runTest {
        val written = backUpEarlier()
        clock.advanceBy(Duration.ofDays(30))
        val madeLater = backUpEarlier()
        clock.advanceBy(Duration.ofDays(-60))

        for (older in listOf(written, zippedAgainUnderAFolder(written), madeLater)) {
            fileIo.documents[BACKUP_URI] = older
            endProcess(Moment.WRITING)
            fileIo.documents[BACKUP_URI] = older

            val next = launchApp()
            assertThat(next.outcomeAtLaunch()).isEqualTo(interrupted(Fate.MAY_BE_INCOMPLETE))
            assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)
            next.backup.dismissOutcome()
            runCurrent()
            assertThat(launchApp().backup.restore(BACKUP_URI)).isEqualTo(RESTORED_ONE)
        }
        assertThat(fileIo.deleted).isEmpty()
    }

    /** The file was made for the backup, but what it holds now came from somewhere else. */
    @Test
    fun anotherBackupInTheFileMadeForThisOneIsNotRemoved() = runTest {
        val another = backUpEarlier()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        endProcess(Moment.WRITING)
        fileIo.documents[BACKUP_URI] = another

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.MAY_BE_INCOMPLETE))

        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(another)
    }

    /** Whole, or without the zip's own directory: from the outside nobody can tell which without reading it all. */
    @Test
    fun aBackupWhoseEndWasBeingWrittenIsKeptAndNamed() = runTest {
        for (missingBytes in listOf(0, ZIP_END_BYTES)) {
            fileIo.documents[BACKUP_URI] = ByteArray(0)
            endProcess(Moment.ENDING, missingBytes)
            val left = fileIo.documents.getValue(BACKUP_URI)

            val next = launchApp()
            assertThat(next.outcomeAtLaunch()).isEqualTo(interrupted(Fate.MAY_BE_INCOMPLETE))
            assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(left)
            next.backup.dismissOutcome()
            runCurrent()
        }
        assertThat(fileIo.deleted).isEmpty()
    }

    @Test
    fun aFileItsProviderNeitherRemovesNorShowsIsNamedForTheHikerToDelete() = runTest {
        for (unhelpful in listOf(fileIo.undeletable, fileIo.unreadable)) {
            fileIo.documents[BACKUP_URI] = ByteArray(0)
            endProcess(Moment.WRITING)
            unhelpful.add(BACKUP_URI)

            val next = launchApp()
            assertThat(next.outcomeAtLaunch()).isEqualTo(interrupted(Fate.MAY_BE_INCOMPLETE))
            next.backup.dismissOutcome()
            runCurrent()
            unhelpful.clear()
        }
        assertThat(fileIo.deleted).isEmpty()
    }

    /** The launch that removed the file ended before it could write that down, and access went with the file. */
    @Test
    fun aFileRemovedByALaunchThatEndedAtOnceIsNotSaidToBeThere() = runTest {
        endProcess(Moment.WRITING)
        fileIo.delete(BACKUP_URI)

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.MAY_BE_INCOMPLETE))
    }

    @Test
    fun aLaunchOnTemporaryStorageLeavesTheCutOffFileAndItsRecordForALaterOne() = runTest {
        endProcess(Moment.WRITING)
        val recorded = record.readText()

        val temporary = launchApp(LibraryStorage { LibraryStorageState.TEMPORARY })
        temporary.backup.checkUnfinished()
        runCurrent()
        temporary.backup.startBackup(OTHER_URI)
        assertThat(temporary.backup.finishedOutcome()).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.LIBRARY_UNAVAILABLE)
        )

        assertThat(fileIo.documents.getValue(BACKUP_URI)).hasLength(CUT_OFF_BYTES)
        assertThat(fileIo.accessKept).containsExactly(BACKUP_URI)
        assertThat(record.readText()).isEqualTo(recorded)
        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(interrupted(Fate.REMOVED))
    }

    /** Its record would be overwritten, and the cut-off file with it forgotten. */
    @Test
    fun aNewBackupDoesNotStartOverAnInterruptionTheHikerHasNotBeenToldOf() = runTest {
        endProcess(Moment.WRITING)
        fileIo.documents[OTHER_URI] = ByteArray(0)

        val next = launchApp()
        next.backup.startBackup(OTHER_URI)

        assertThat(next.backup.finishedOutcome()).isEqualTo(interrupted(Fate.REMOVED))
        assertThat(fileIo.documents).isEmpty()
        next.backup.dismissOutcome()
        runCurrent()
        fileIo.documents[OTHER_URI] = ByteArray(0)
        next.backup.startBackup(OTHER_URI)
        assertThat(
            next.backup.finishedOutcome()
        ).isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 0, photoCount = 0))
    }

    @Test
    fun aRestoreThatDidNotFinishIsSaidAndItsStagedCopyRemoved() = runTest {
        backUpEarlier()
        val ended = launchApp()
        val end = ProcessEnd(Moment.READING)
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
        assertThat(phone.backup.finishedOutcome()).isEqualTo(BACKED_UP_ONE)
        assertThat(record.exists()).isFalse()
        assertThat(fileIo.accessKept).isEmpty()

        phone.backup.startRestore(BACKUP_URI)
        assertThat(phone.backup.finishedOutcome()).isInstanceOf(LibraryBackupOutcome.Restored::class.java)
        assertThat(record.exists()).isFalse()
        assertSaysNothingAtLaunch()
    }

    /** Access outlives the record by a moment, and a process can end in it. */
    @Test
    fun accessToAFinishedBackupThatOutlivedItsProcessIsLetGoAtTheNextLaunch() = runTest {
        backUpEarlier()
        fileIo.keepAccess(BACKUP_URI)

        assertSaysNothingAtLaunch()

        assertThat(fileIo.accessKept).isEmpty()
        assertThat(fileIo.documents).containsKey(BACKUP_URI)
    }

    @Test
    fun aCacheClearedWhileTheOlderFileIsOpenedCostsNothing() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        fileIo.onWriteOpen = { assertThat(context.cacheDir.resolve("library_backup.zip").delete()).isTrue() }

        phone.backup.startBackup(BACKUP_URI)

        assertThat(phone.backup.finishedOutcome()).isEqualTo(BACKED_UP_ONE)
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isNotEqualTo(older)
        assertThat(launchApp().backup.restore(BACKUP_URI)).isEqualTo(RESTORED_ONE)
    }

    @Test
    fun aPhoneWithoutRoomForASecondCopyWritesStraightIntoTheOlderBackup() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        phone.backup.backupWriter.freeBytes = { 0L }
        fileIo.onWriteOpen = { assertThat(context.cacheDir.resolve("library_backup.zip").exists()).isFalse() }

        phone.backup.startBackup(BACKUP_URI)

        assertThat(phone.backup.finishedOutcome()).isEqualTo(BACKED_UP_ONE)
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isNotEqualTo(older)
    }

    /** Refused before it was opened, or never opened at all: whatever its provider shows, it is as it was. */
    @Test
    fun aBackupThatNeverOpenedTheOlderFileDoesNotCastDoubtOnIt() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        fileIo.onWriteOpen = { throw FileNotFoundException("Offline") }
        assertThat(phone.backup.backUp(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
        )

        phone.db.hikeDao().getAllFinishedHikes().forEach { phone.db.hikeDao().deleteRouteChunks(it.id) }
        fileIo.unreadable.add(BACKUP_URI)
        val refused = phone.backup.backUp(BACKUP_URI) as LibraryBackupOutcome.Failed

        assertThat(refused.reason).isEqualTo(LibraryBackupFailure.UNREADABLE_ROUTE)
        assertThat(refused.incompleteFile).isNull()
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)
    }

    /** With the app still running, too: the provider may have dropped the failed upload, or not. */
    @Test
    fun aBackupThatFailsOverAnOlderFileNamesItAndNeverRemovesIt() = runTest {
        val older = backUpEarlier()
        for (dropsFailedWrites in listOf(true, false)) {
            val phone = launchApp()
            phone.importHike()
            fileIo.dropsFailedWrites = dropsFailedWrites
            fileIo.failWritesAfterBytes = CUT_OFF_BYTES

            phone.backup.startBackup(BACKUP_URI)

            assertThat(phone.backup.finishedOutcome()).isEqualTo(
                LibraryBackupOutcome.Failed(
                    LibraryBackupOperation.BACK_UP,
                    LibraryBackupFailure.WRITE_FAILED,
                    incompleteFile = FILE_NAME
                )
            )
            val left = fileIo.documents.getValue(BACKUP_URI)
            if (dropsFailedWrites) assertThat(left).isEqualTo(older) else assertThat(left).hasLength(CUT_OFF_BYTES)
        }
        assertThat(fileIo.deleted).isEmpty()
        assertSaysNothingAtLaunch()
    }

    /** Backs a hike up to [BACKUP_URI] and lets the process end at [moment]. */
    private suspend fun TestScope.endProcess(moment: Moment, bytes: Int = CUT_OFF_BYTES) {
        val phone = launchApp()
        phone.importHike()
        val end = ProcessEnd(moment, bytes, record)
        fileIo.processEnd = end
        assertThat(phone.backup.startBackup(BACKUP_URI)).isTrue()
        end.reached.await()
        fileIo.processEnd = null
    }

    private fun zippedAgainUnderAFolder(archive: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zipped ->
            ZipInputStream(ByteArrayInputStream(archive)).use { entries ->
                generateSequence { entries.nextEntry }.forEach { entry ->
                    zipped.putNextEntry(ZipEntry("My Backup/${entry.name}"))
                    entries.copyTo(zipped)
                }
            }
        }
        return out.toByteArray()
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

    private fun TestScope.assertSaysNothingAtLaunch() {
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

        /** The record a zip ends with, without which most apps refuse it. */
        const val ZIP_END_BYTES = 22
        val BACKED_UP_ONE = LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 0)
        val RESTORED_ONE =
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 0)
    }
}
