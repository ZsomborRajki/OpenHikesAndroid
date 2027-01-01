package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchJournalRead
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.WatchJournalEntry
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileWatchJournalStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "recording") }
    private val store by lazy { FileWatchJournalStore(directory, heightOfEarlierVersion = { null }) }
    private val began = WatchJournalEntry.Began("walk-1", 1_000L, null)
    private val point = WatchJournalEntry.Point(RecordingPoint(47.0, 19.0, 6_000L, 5.0))

    private fun entries(read: WatchJournalRead?): List<WatchJournalEntry> = (read as WatchJournalRead.Entries).entries

    @Test
    fun noJournalIsNoWalk() {
        assertThat(store.read()).isNull()
    }

    @Test
    fun entriesReadBackInTheOrderWritten() {
        store.begin(began)
        store.append(listOf(point))
        store.append(listOf(WatchJournalEntry.Paused(7_000L), WatchJournalEntry.Resumed(9_000L)))

        assertThat(entries(FileWatchJournalStore(directory, heightOfEarlierVersion = { null }).read()))
            .containsExactly(began, point, WatchJournalEntry.Paused(7_000L), WatchJournalEntry.Resumed(9_000L))
            .inOrder()
    }

    @Test
    fun beginningANewWalkReplacesTheLastJournalWhole() {
        store.begin(began)
        store.append(listOf(point))

        val next = WatchJournalEntry.Began("walk-2", 9_000L, "Ridge Loop")
        store.begin(next)

        assertThat(entries(store.read())).containsExactly(next)
        assertThat(directory.listFiles()!!.map { it.name }).containsExactly("journal.jsonl")
    }

    @Test
    fun aTornLastLineIsLeftOutAndTheNextEntryStillReads() {
        store.begin(began)
        store.append(listOf(point))
        val file = File(directory, "journal.jsonl")
        file.appendBytes(WatchJournalCodec.encodeLine(WatchJournalEntry.Paused(7_000L)).copyOf(6))

        assertThat(entries(store.read())).containsExactly(began, point).inOrder()
        store.append(listOf(WatchJournalEntry.Paused(8_000L)))

        assertThat(entries(store.read()))
            .containsExactly(began, point, WatchJournalEntry.Unreadable, WatchJournalEntry.Paused(8_000L)).inOrder()
    }

    @Test
    fun readingNeverChangesTheFileAndKeepsEveryRecordAfterOneThatDoesNotRead() {
        store.begin(began)
        store.append(listOf(point))
        val file = File(directory, "journal.jsonl")
        file.appendBytes("{\"e\":\"lap\",\"at\":6500}\n".encodeToByteArray())
        val later = WatchJournalEntry.Point(RecordingPoint(47.0001, 19.0, 11_000L, 5.0))
        store.append(listOf(later))
        file.appendBytes("{\"e\":\"pau".encodeToByteArray())
        val before = file.readBytes()

        val read = store.read() as WatchJournalRead.Entries

        assertThat(read.entries).containsExactly(began, point, WatchJournalEntry.Unreadable, later).inOrder()
        assertThat(read.skippedRecords).isEqualTo(1)
        assertThat(file.readBytes()).isEqualTo(before)
    }

    @Test
    fun aJournalThatCannotBeReadIsSaidSoAndKept() {
        directory.mkdirs()
        val file = File(directory, "journal.jsonl")
        file.writeText("not a journal")

        assertThat(store.read()).isEqualTo(WatchJournalRead.Unreadable)
        assertThat(file.readText()).isEqualTo("not a journal")
    }

    @Test
    fun clearingAnUndeletableJournalLeavesNoWalk() {
        store.begin(began)
        store.append(listOf(point))
        store.clear()

        assertThat(entries(store.read())).isEmpty()
    }

    @Test
    fun removingLeavesNoJournal() {
        store.begin(began)

        store.remove()
        store.remove()

        assertThat(store.read()).isNull()
    }
}
