package app.openhikes.core.data

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupOutcome.Interrupted
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryTransferJournalTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val recordFile: File
        get() = File(folder.root, "record.json")

    /** A restart must not bring back an earlier record: one from before the file was opened calls it unchanged. */
    @Test
    fun everyChangeOfTheRecordIsSyncedToTheDirectoryBeforeTheBackupGoesOn() = runTest {
        val synced = mutableListOf<Interrupted?>()
        val journal = journal { directory ->
            assertThat(directory).isEqualTo(folder.root)
            synced += recordFile.takeIf(File::exists)?.let { Json.decodeFromString<Interrupted>(it.readText()) }
        }

        for (file in listOf(OLDER_FILE, OLDER_FILE.copy(isUntouchedOlderFile = false))) {
            journal.record(file)
            assertThat(synced.last()).isEqualTo(Interrupted(file))
        }
        journal.strikeOff()

        assertThat(synced).hasSize(3)
        assertThat(synced.last()).isNull()
    }

    @Test
    fun aHikerToldTwiceDoesNotStrikeOffWhatWasBegunSince() = runTest {
        journal().record(OLDER_FILE)
        val next = journal()
        assertThat(next.interruption()).isEqualTo(Interrupted(OLDER_FILE))
        next.told()
        assertThat(next.interruption()).isNull()

        next.record(backupFile = null)
        next.told()

        assertThat(journal().interruption()).isEqualTo(Interrupted(backupFile = null))
    }

    @Test
    fun aRecordThatCannotBeReadSaysNothing() = runTest {
        recordFile.writeText("{\"backupFile\":")

        assertThat(journal().interruption()).isNull()
    }

    private fun TestScope.journal(syncDirectory: (File) -> Unit = {}) = LibraryTransferJournal(
        recordFile = recordFile,
        stagedFiles = emptyList(),
        libraryStorage = LibraryStorage.Durable,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        syncDirectory = syncDirectory
    )

    private companion object {
        val OLDER_FILE = InterruptedBackupFile("My Hikes.zip", isUntouchedOlderFile = true)
    }
}
