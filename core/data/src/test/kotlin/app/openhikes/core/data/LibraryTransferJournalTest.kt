package app.openhikes.core.data

import app.openhikes.core.common.backup.LibraryTransferRecord
import app.openhikes.core.common.backup.LibraryTransferRecord.Stage
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.InterruptedBackupFile.Fate
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryTransferJournalTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val fileIo = InMemoryLibraryArchiveFileIo()
    private val recordFile: File
        get() = File(folder.root, "record.json")

    /** A restart must not bring back an earlier record: one from before the writing would let a file go. */
    @Test
    fun everyChangeOfTheRecordIsSyncedToTheDirectoryBeforeTheBackupGoesOn() = runTest {
        val synced = mutableListOf<LibraryTransferRecord.Backup?>()
        val journal = journal { directory ->
            assertThat(directory).isEqualTo(folder.root)
            synced += recordFile.takeIf(File::exists)?.let { LibraryTransferRecord.decodeOrNull(it.readText()) }?.backup
        }

        assertThat(journal.beginBackup(URI)).isFalse()
        val picked = LibraryTransferRecord.Backup(URI, name = NAME, replacesFile = false)
        assertThat(synced).containsExactly(LibraryTransferRecord.Backup(URI), picked).inOrder()

        for (stage in listOf(Stage.OPENING, Stage.WRITING)) {
            journal.reached(stage)
            assertThat(synced.last()).isEqualTo(picked.copy(stage = stage))
        }

        journal.end()
        assertThat(synced).hasSize(5)
        assertThat(synced.last()).isNull()
    }

    /** A cloud provider may fetch the whole older backup only to open it. */
    @Test
    fun anOlderFileIsNotOpenedToSeeThatItHoldsSomething() = runTest {
        fileIo.documents[URI] = ByteArray(3)

        assertThat(journal().beginBackup(URI)).isTrue()

        assertThat(fileIo.lookedInside).isEmpty()
    }

    /** Built beside it in case it holds something, but whether it did is said only once that is known. */
    @Test
    fun aFileItsProviderDidNotShowIsNotSaidToBeAnOlderOneThatWasKept() = runTest {
        val fates = mapOf(
            ByteArray(0) to Fate.REMOVED,
            ByteArray(3) to Fate.OLDER_FILE_KEPT,
            null to Fate.MAY_BE_INCOMPLETE
        )
        for ((contentsAtLaunch, fate) in fates) {
            fileIo.unreadable.add(URI)
            assertThat(journal().beginBackup(URI)).isTrue()
            contentsAtLaunch?.let {
                fileIo.unreadable.clear()
                fileIo.documents[URI] = it
            }

            val next = journal()

            assertThat(next.cleanUp()?.backupFile).isEqualTo(InterruptedBackupFile(NAME, fate))
            next.told()
        }
    }

    private fun TestScope.journal(syncDirectory: (File) -> Unit = {}) = LibraryTransferJournal(
        recordFile = recordFile,
        stagedFiles = emptyList(),
        fileIo = fileIo,
        libraryStorage = LibraryStorage.Durable,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        syncDirectory = syncDirectory
    )

    private companion object {
        const val NAME = "My Hikes.zip"
        const val URI = "content://picked/My%20Hikes.zip"
    }
}
