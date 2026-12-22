package app.openhikes.core.common.watch

import app.openhikes.core.model.HikeClockMark
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchWalk
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchJournalCodecTest {
    private val began = WatchJournalEntry.Began(
        walkId = "walk-1",
        startedAtEpochMillis = 1_000L,
        trailName = "Ridge Loop"
    )
    private val point = WatchJournalEntry.Point(
        RecordingPoint(
            latitude = 47.5,
            longitude = 19.05,
            timestampEpochMillis = 6_000L,
            horizontalAccuracyMeters = 4.0,
            elevationMeters = 512.5,
            courseDegrees = 90.0,
            speedMps = 1.2,
            flags = RecordingPointFlags.RESUMED
        )
    )

    private fun journal(vararg entries: WatchJournalEntry): ByteArray =
        entries.map(WatchJournalCodec::encodeLine).reduce { all, line -> all + line }

    private fun entriesOf(bytes: ByteArray): WatchJournalRead.Entries {
        val read = WatchJournalCodec.decode(bytes)
        assertThat(read).isInstanceOf(WatchJournalRead.Entries::class.java)
        return read as WatchJournalRead.Entries
    }

    @Test
    fun everyEntryReadsBackAsItWasWritten() {
        val entries = listOf(
            began,
            point,
            WatchJournalEntry.Paused(7_000L),
            WatchJournalEntry.Resumed(9_000L),
            WatchJournalEntry.AutoPaused(9_500L)
        )
        val bytes = journal(*entries.toTypedArray())

        val read = entriesOf(bytes)

        assertThat(read.entries).containsExactlyElementsIn(entries).inOrder()
        assertThat(read.skippedRecords).isEqualTo(0)
        assertThat(read.tornTailBytes).isEqualTo(0)
    }

    @Test
    fun theHikeClocksMarkIsKeptAndALineWrittenBeforeThereWasOneStillReads() {
        val mark =
            HikeClockMark(epochMillis = 1_000L, elapsedRealtimeMillis = 40L, wallEpochMillis = 900L, bootCount = 7)
        val marked =
            listOf(began.copy(clockMark = mark), point.copy(clockMark = mark), WatchJournalEntry.Resumed(9_000L, mark))
        assertThat(entriesOf(journal(*marked.toTypedArray())).entries).containsExactlyElementsIn(marked).inOrder()

        val before = journal(began, point, WatchJournalEntry.Resumed(9_000L))
        assertThat(before.decodeToString()).doesNotContain("\"c\":{")
        assertThat(entriesOf(before).entries).containsExactly(began, point, WatchJournalEntry.Resumed(9_000L)).inOrder()
    }

    @Test
    fun aLineTornByADyingProcessCostsThatLineAlone() {
        val whole = journal(began, point)
        val torn = whole + WatchJournalCodec.encodeLine(WatchJournalEntry.Paused(7_000L)).copyOf(9)

        val read = entriesOf(torn)

        assertThat(read.entries).containsExactly(began, point).inOrder()
        assertThat(read.tornTailBytes).isEqualTo(torn.size - whole.size)
    }

    @Test
    fun aLineThatCannotBeReadCostsThatLineAndKeepsEveryLineAfterIt() {
        val paused = WatchJournalEntry.Paused(7_000L)
        val garbled = journal(began) + "{not json}\n".encodeToByteArray() + journal(point, paused)

        val read = entriesOf(garbled)

        assertThat(read.entries).containsExactly(began, WatchJournalEntry.Unreadable, point, paused).inOrder()
        assertThat(read.skippedRecords).isEqualTo(1)
    }

    @Test
    fun aKindALaterVersionWroteIsOneLostRecordNotTheEndOfTheJournal() {
        val later = journal(began) + "{\"e\":\"lap\",\"at\":6500}\n".encodeToByteArray() + journal(point)

        assertThat(entriesOf(later).entries).containsExactly(began, WatchJournalEntry.Unreadable, point).inOrder()
    }

    @Test
    fun aSecondStartIsNotPartOfTheWalk() {
        val bytes = journal(began, point, began.copy(walkId = "walk-2"))

        assertThat(entriesOf(bytes).entries).containsExactly(began, point, WatchJournalEntry.Unreadable).inOrder()
    }

    @Test
    fun theNewlineAWritePutsAfterATornLineIsNoRecord() {
        val torn = journal(began) + "{\"e\":\"po".encodeToByteArray() + "\n".encodeToByteArray() + journal(point)

        val read = entriesOf(torn)

        assertThat(read.entries).containsExactly(began, WatchJournalEntry.Unreadable, point).inOrder()
        assertThat(read.tornTailBytes).isEqualTo(0)
    }

    @Test
    fun aCourseOfAFullTurnIsNeverWrittenAndNeverReadAsAPoint() {
        val fullTurn = point.point.copy(courseDegrees = 360.0)

        assertThat(WatchWalk.isValidPoint(fullTurn)).isFalse()
        assertThat(entriesOf(journal(began, WatchJournalEntry.Point(fullTurn))).entries)
            .containsExactly(began, WatchJournalEntry.Unreadable)
            .inOrder()
    }

    @Test
    fun aFileWithBytesButNoStartIsUnreadableNotEmpty() {
        assertThat(WatchJournalCodec.decode(journal(point))).isEqualTo(WatchJournalRead.Unreadable)
        assertThat(WatchJournalCodec.decode("garbage".encodeToByteArray())).isEqualTo(WatchJournalRead.Unreadable)
    }

    @Test
    fun anEmptyFileHoldsNoEntries() {
        val read = entriesOf(ByteArray(0))

        assertThat(read.entries).isEmpty()
        assertThat(read.skippedRecords).isEqualTo(0)
    }

    @Test
    fun impossibleValuesNeverBecomeAPoint() {
        val offTheGlobe = """{"e":"point","p":{"la":95.0,"lo":19.0,"t":6000,"a":4.0}}""" + "\n"
        val negativeAccuracy = """{"e":"point","p":{"la":47.0,"lo":19.0,"t":6000,"a":-1.0}}""" + "\n"
        val badId = """{"e":"began","v":1,"walkId":"../x","at":1000}""" + "\n"

        assertThat(entriesOf(journal(began) + offTheGlobe.encodeToByteArray()).entries)
            .containsExactly(began, WatchJournalEntry.Unreadable)
            .inOrder()
        assertThat(entriesOf(journal(began) + negativeAccuracy.encodeToByteArray()).entries)
            .containsExactly(began, WatchJournalEntry.Unreadable)
            .inOrder()
        assertThat(WatchJournalCodec.decode(badId.encodeToByteArray())).isEqualTo(WatchJournalRead.Unreadable)
    }

    @Test
    fun aJournalFromALaterVersionIsNotGuessedAt() {
        val later = """{"e":"began","v":2,"walkId":"walk-1","at":1000}""" + "\n"

        assertThat(WatchJournalCodec.decode(later.encodeToByteArray())).isEqualTo(WatchJournalRead.Unreadable)
    }
}
