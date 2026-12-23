package app.openhikes.core.data

import app.openhikes.core.common.backup.LibraryTransferRecord
import app.openhikes.core.common.backup.LibraryTransferRecord.Stage
import app.openhikes.core.common.storage.LibraryStorage
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTransferJournalTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** A restart must not bring back an earlier record: one from before the end would let a whole backup go. */
    @Test
    fun everyChangeOfTheRecordIsSyncedToTheDirectoryBeforeTheBackupGoesOn() = runTest {
        val recordFile = File(folder.root, "record.json")
        val synced = mutableListOf<LibraryTransferRecord.Backup?>()
        val journal = LibraryTransferJournal(
            recordFile = recordFile,
            stagedFiles = emptyList(),
            fileIo = InMemoryLibraryArchiveFileIo(),
            libraryStorage = LibraryStorage.Durable,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            syncDirectory = { directory ->
                assertThat(directory).isEqualTo(folder.root)
                synced +=
                    recordFile.takeIf(File::exists)?.let { LibraryTransferRecord.decodeOrNull(it.readText()) }?.backup
            }
        )

        assertThat(journal.beginBackup(URI, CREATED_AT)).isFalse()
        val asked = LibraryTransferRecord.Backup(URI, CREATED_AT)
        val picked = asked.copy(name = "Mine.zip", replacesFile = false)
        assertThat(synced).containsExactly(asked, picked).inOrder()

        for (stage in listOf(Stage.OPENING, Stage.WRITING, Stage.FINISHING)) {
            journal.reached(stage)
            assertThat(synced.last()).isEqualTo(picked.copy(stage = stage))
        }

        journal.end()
        assertThat(synced).hasSize(6)
        assertThat(synced.last()).isNull()
    }

    private companion object {
        const val URI = "content://picked/Mine.zip"
        const val CREATED_AT = 1_780_000_000_000L
    }
}
