package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.ProcessEnd.Moment
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.time.Duration
import java.util.zip.ZipInputStream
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
    private val stagedBackup = File(context.cacheDir, "library_backup.zip")

    @After
    fun tearDown() {
        phones.forEach(BackupTestPhone::close)
    }

    /**
     * What is at its address may be another device's whole backup by then, or an older one its
     * provider went back to, and cannot be told from what this app left.
     */
    @Test
    fun theFileOfACutOffBackupIsNamedAtEachLaunchUntilDismissedAndNothingIsDeleted() = runTest {
        for (pickedOlderFile in listOf(false, true)) {
            for (moment in listOf(Moment.OPENING, Moment.OPENED, Moment.WRITING)) {
                if (pickedOlderFile) backUpEarlier() else fileIo.documents[BACKUP_URI] = ByteArray(0)
                endProcess(moment)
                val left = fileIo.documents.getValue(BACKUP_URI)

                assertThat(launchApp().outcomeAtLaunch()).isEqualTo(CUT_OFF)
                // That launch ended before the hiker read it.
                val next = launchApp()
                assertThat(next.outcomeAtLaunch()).isEqualTo(CUT_OFF)
                dismissOutcome(next)
                assertThat(next.backup.state.value).isEqualTo(LibraryBackupState.Idle)
                assertSaysNothingAtLaunch()

                assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(left)
            }
        }
        assertThat(fileIo.deleted).isEmpty()
    }

    @Test
    fun aBackupThatEndedWhileItsProviderWasAskedTouchedNothingAndIsNotSaid() = runTest {
        endProcess(Moment.ASKING)

        assertSaysNothingAtLaunch()
    }

    @Test
    fun anOlderBackupIsSaidToBeUnchangedWhileTheNewOneIsStillBuiltBesideIt() = runTest {
        val older = backUpEarlier()

        endProcessWhileBuilding(older)

        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(
            LibraryBackupOutcome.Interrupted(InterruptedBackupFile(FILE_NAME, isUntouchedOlderFile = true))
        )
        assertThat(stagedBackup.exists()).isFalse()
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)
    }

    /** Built beside it in case it holds something, but there may never have been one. Its address is no name for it. */
    @Test
    fun aFileItsProviderDidNotShowIsNeitherNamedNorSaidToBeAnOlderOne() = runTest {
        val older = backUpEarlier()
        fileIo.unreadable.add(BACKUP_URI)

        endProcessWhileBuilding(older)

        assertThat(launchApp().outcomeAtLaunch())
            .isEqualTo(LibraryBackupOutcome.Interrupted(InterruptedBackupFile(name = null)))
    }

    @Test
    fun aLaunchOnTemporaryStorageLeavesTheRecordForALaterOneAndClearsWhatWasStaged() = runTest {
        endProcess(Moment.WRITING)
        val recorded = record.readText()
        val stagedRestore = context.cacheDir.resolve("library_restore").apply { resolve("left").mkdirs() }
        stagedBackup.writeText("left")

        val temporary = launchApp(LibraryStorage { LibraryStorageState.TEMPORARY })
        temporary.backup.checkUnfinished()
        runCurrent()
        assertThat(temporary.backup.state.value).isEqualTo(LibraryBackupState.Idle)
        assertThat(stagedRestore.exists()).isFalse()
        assertThat(stagedBackup.exists()).isFalse()
        temporary.backup.startBackup(OTHER_URI)
        assertThat(temporary.backup.finishedOutcome()).isEqualTo(
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.LIBRARY_UNAVAILABLE)
        )
        dismissOutcome(temporary)

        assertThat(record.readText()).isEqualTo(recorded)
        assertThat(launchApp().outcomeAtLaunch()).isEqualTo(CUT_OFF)
    }

    /** Its record would be overwritten, and the cut-off file with it forgotten. */
    @Test
    fun aBackupOrRestoreAskedForBeforeTheHikerWasToldGivesTheSameWordAndTouchesNothing() = runTest {
        endProcess(Moment.WRITING)
        fileIo.documents[OTHER_URI] = ByteArray(0)
        val documents = fileIo.documents.toMap()
        val next = launchApp()

        next.backup.startRestore(BACKUP_URI)
        assertThat(next.backup.finishedOutcome()).isEqualTo(CUT_OFF)
        for (picked in listOf(OTHER_URI, BACKUP_URI)) {
            next.backup.startBackup(picked)
            assertThat(next.backup.finishedOutcome()).isEqualTo(CUT_OFF)
        }
        assertThat(fileIo.documents).isEqualTo(documents)

        dismissOutcome(next)
        next.backup.startBackup(OTHER_URI)
        assertThat(next.backup.finishedOutcome()).isEqualTo(BACKED_UP_NONE)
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
    fun aFinishedBackupOrRestoreLeavesNoRecord() = runTest {
        val phone = launchApp()
        phone.importHike()
        phone.backup.startBackup(BACKUP_URI)
        assertThat(phone.backup.finishedOutcome()).isEqualTo(BACKED_UP_ONE)
        assertThat(record.exists()).isFalse()

        phone.backup.startRestore(BACKUP_URI)
        assertThat(phone.backup.finishedOutcome()).isInstanceOf(LibraryBackupOutcome.Restored::class.java)
        assertThat(record.exists()).isFalse()
        assertSaysNothingAtLaunch()
    }

    @Test
    fun aCacheClearedWhileTheOlderFileIsOpenedCostsNothing() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        fileIo.onWriteOpen = { assertThat(stagedBackup.delete()).isTrue() }

        phone.backup.startBackup(BACKUP_URI)

        assertThat(phone.backup.finishedOutcome()).isEqualTo(BACKED_UP_ONE)
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isNotEqualTo(older)
        assertThat(launchApp().backup.restore(BACKUP_URI)).isEqualTo(RESTORED_ONE)
    }

    /** The document may be on this phone too, and its old contents are gone once the copying starts. */
    @Test
    fun aPhoneWithoutRoomForBothCopiesWritesStraightIntoTheOlderBackup() = runTest {
        val phone = launchApp()
        phone.importHike()
        phone.backup.backUp(BACKUP_URI)
        val roomForBoth = LibraryRestoreStaging.FREE_SPACE_RESERVE_BYTES +
            2 * unpackedBytes(fileIo.documents.getValue(BACKUP_URI))

        for ((freeBytes, isStaged) in listOf(0L to false, roomForBoth - 1 to false, roomForBoth to true)) {
            phone.backup.backupWriter.freeBytes = { freeBytes }
            fileIo.onWriteOpen = {
                assertThat(stagedBackup.exists()).isEqualTo(isStaged)
            }
            assertThat(phone.backup.backUp(BACKUP_URI)).isEqualTo(BACKED_UP_ONE)
        }
    }

    /** Another app may fill the phone while the new backup is built, and copying it would cost the older one. */
    @Test
    fun anOlderBackupIsNotOpenedWhenTheRoomForTheCopyIsGoneByThen() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        for ((spareBytes, outcome) in listOf(-1L to WRITE_FAILED, 0L to BACKED_UP_ONE)) {
            fileIo.opened.clear()
            phone.backup.backupWriter.freeBytes = {
                val copy = stagedBackup.length()
                if (copy == 0L) Long.MAX_VALUE else LibraryRestoreStaging.FREE_SPACE_RESERVE_BYTES + copy + spareBytes
            }

            assertThat(phone.backup.backUp(BACKUP_URI)).isEqualTo(outcome)

            assertThat(fileIo.opened.isEmpty()).isEqualTo(outcome == WRITE_FAILED)
            assertThat(fileIo.documents.getValue(BACKUP_URI).contentEquals(older)).isEqualTo(outcome == WRITE_FAILED)
            assertThat(stagedBackup.exists()).isFalse()
        }
        assertThat(fileIo.deleted).isEmpty()
    }

    @Test
    fun aBackupThatFailsBeforeTheOlderFileIsOpenedLeavesItAsItWas() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        fileIo.onWriteOpen = { throw FileNotFoundException("Offline") }
        assertThat(phone.backup.backUp(BACKUP_URI)).isEqualTo(WRITE_FAILED)

        phone.db.hikeDao().getAllFinishedHikes().forEach { phone.db.hikeDao().deleteRouteChunks(it.id) }
        fileIo.unreadable.add(BACKUP_URI)
        val refused = phone.backup.backUp(BACKUP_URI) as LibraryBackupOutcome.Failed

        assertThat(refused.reason).isEqualTo(LibraryBackupFailure.UNREADABLE_ROUTE)
        assertThat(fileIo.deleted).isEmpty()
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)
        assertSaysNothingAtLaunch()
    }

    @Test
    fun aBackupThatFailsPartWayOverAnOlderFileIsDeletedLikeAnyOther() = runTest {
        backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        fileIo.failWritesAfterBytes = CUT_OFF_BYTES

        assertThat(phone.backup.backUp(BACKUP_URI)).isEqualTo(WRITE_FAILED)

        assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
        assertSaysNothingAtLaunch()
    }

    /**
     * A phone can be too full for the record and still have a cloud provider take the backup. So the
     * record is written before the document is opened, where failing costs nothing, and never after,
     * where the backup would be deleted for it.
     */
    @Test
    fun aRecordThatCannotBeWrittenNeverCostsABackupThatWasOpened() = runTest {
        val older = backUpEarlier()
        val phone = launchApp()
        phone.importHike()
        val inTheWay = File(record.parentFile, "${record.name}.tmp")
        inTheWay.mkdirs()
        fileIo.opened.clear()

        assertThat(phone.backup.backUp(BACKUP_URI)).isEqualTo(WRITE_FAILED)
        assertThat(fileIo.opened).isEmpty()
        assertThat(fileIo.documents.getValue(BACKUP_URI)).isEqualTo(older)

        inTheWay.delete()
        fileIo.onWriteOpen = { inTheWay.mkdirs() }
        assertThat(phone.backup.backUp(BACKUP_URI)).isEqualTo(BACKED_UP_ONE)
        assertThat(fileIo.deleted).isEmpty()
    }

    /** Backs a hike up to [BACKUP_URI] and lets the process end at [moment]. */
    private suspend fun TestScope.endProcess(moment: Moment) {
        val phone = launchApp()
        phone.importHike()
        val end = ProcessEnd(moment, CUT_OFF_BYTES)
        fileIo.processEnd = end
        assertThat(phone.backup.startBackup(BACKUP_URI)).isTrue()
        end.reached.await()
        fileIo.processEnd = null
    }

    /** As [endProcess], before the picked document, which holds [older], is opened. */
    private suspend fun TestScope.endProcessWhileBuilding(older: ByteArray) {
        val phone = launchApp()
        phone.importHike()
        lateinit var recorded: ByteArray
        phone.backup.backupWriter.freeBytes = {
            recorded = record.readBytes()
            Long.MAX_VALUE
        }
        phone.backup.backUp(BACKUP_URI)
        // Nothing of that process runs for good, so what it left on the phone is put back instead.
        record.writeBytes(recorded)
        fileIo.documents[BACKUP_URI] = older
        stagedBackup.writeBytes(older)
    }

    private fun unpackedBytes(archive: ByteArray): Long = ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
        generateSequence { zip.nextEntry }.sumOf { zip.readBytes().size.toLong() }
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

    private fun TestScope.dismissOutcome(phone: BackupTestPhone) {
        phone.backup.dismissOutcome()
        runCurrent()
    }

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

    private companion object {
        const val FILE_NAME = "OpenHikes Library 2026-12-14.zip"
        const val BACKUP_URI = "content://picked/$FILE_NAME"
        const val OTHER_URI = "content://picked/Other.zip"
        const val CUT_OFF_BYTES = 500
        val CUT_OFF = LibraryBackupOutcome.Interrupted(InterruptedBackupFile(FILE_NAME))
        val WRITE_FAILED =
            LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
        val BACKED_UP_NONE = LibraryBackupOutcome.BackedUp(hikeCount = 0, photoCount = 0)
        val BACKED_UP_ONE = LibraryBackupOutcome.BackedUp(hikeCount = 1, photoCount = 0)
        val RESTORED_ONE =
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 0)
    }
}
