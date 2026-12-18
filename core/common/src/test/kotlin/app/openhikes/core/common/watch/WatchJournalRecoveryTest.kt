package app.openhikes.core.common.watch

import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchRecordingSession
import com.google.common.truth.Truth.assertThat
import java.util.Random
import org.junit.Test

/**
 * A journal recovers every whole record it holds: cut off anywhere, or with any one record
 * damaged, nothing but the torn or damaged record is lost, and a lost record never becomes distance
 * the hiker may not have walked.
 */
class WatchJournalRecoveryTest {
    private val start = 1_767_225_600_000L

    /** A walk with fixes, two pauses, and a stretch of fixes far apart, recorded by the watch's rules. */
    private fun recordedJournal(seed: Long): List<WatchJournalEntry> {
        val random = Random(seed)
        val began = WatchJournalEntry.Began("walk-$seed", start, trailName = "Ridge")
        val session = WatchRecordingSession.begin(began)
        val entries = mutableListOf<WatchJournalEntry>(began)
        var at = start
        var meters = 0.0
        repeat(60) { step ->
            at += 5_000L
            meters += 4.0 + random.nextDouble() * 6.0
            val entry: WatchJournalEntry? = when {
                step % 20 == 10 -> session.pauseEntry(at)
                step % 20 == 14 -> session.resumeEntry(at)
                else -> session.admit(
                    LocationFix(47.0 + meters / 111_195.0, 19.0, at, 4.0, speedMps = 1.4),
                    nowEpochMillis = at
                )?.let(WatchJournalEntry::Point)
            }
            if (entry != null) {
                check(session.apply(entry))
                entries += entry
            }
        }
        return entries
    }

    private fun bytesOf(entries: List<WatchJournalEntry>): List<ByteArray> = entries.map(WatchJournalCodec::encodeLine)

    private fun ByteArray.plus(lines: List<ByteArray>): ByteArray = lines.fold(this) { all, line -> all + line }

    @Test
    fun everyPrefixOfAJournalRecoversEveryRecordItHoldsWhole() {
        val entries = recordedJournal(seed = 7L)
        val lines = bytesOf(entries)
        val all = ByteArray(0).plus(lines)
        val ends = lines.runningFold(0) { end, line -> end + line.size }.drop(1)

        for (length in 1..all.size) {
            val whole = ends.count { it <= length }
            val read = WatchJournalCodec.decode(all.copyOf(length))

            if (whole == 0) {
                assertThat(read).isEqualTo(WatchJournalRead.Unreadable)
            } else {
                read as WatchJournalRead.Entries
                assertThat(read.entries).containsExactlyElementsIn(entries.take(whole)).inOrder()
                assertThat(read.skippedRecords).isEqualTo(0)
                assertThat(read.tornTailBytes).isEqualTo(length - ends[whole - 1])
            }
        }
    }

    @Test
    fun aJournalWithAnyOneRecordDamagedRecoversEveryOtherRecord() {
        repeat(SEEDS) { seed ->
            val entries = recordedJournal(seed.toLong())
            val lines = bytesOf(entries)
            val original = checkNotNull(WatchRecordingSession.replay(entries))
            for (damaged in 1 until lines.size) {
                val garbled = lines.toMutableList().also {
                    it[damaged] =
                        garble(it[damaged], Random(seed * 31L + damaged))
                }

                val read = WatchJournalCodec.decode(ByteArray(0).plus(garbled)) as WatchJournalRead.Entries

                val expected = entries.toMutableList().also { it[damaged] = WatchJournalEntry.Unreadable }
                assertThat(read.entries).containsExactlyElementsIn(expected).inOrder()
                assertThat(read.skippedRecords).isEqualTo(1)

                val recovered = checkNotNull(WatchRecordingSession.replay(read.entries))
                val lostPoint = if (entries[damaged] is WatchJournalEntry.Point) 1 else 0
                assertThat(recovered.pointCount).isEqualTo(original.pointCount - lostPoint)
                // A lost record never adds ground: a straight line across a lost point is no longer
                // than the two legs it replaces, and a lost pause or resume is still a break.
                assertThat(recovered.distanceMeters).isAtMost(original.distanceMeters + 1e-6)
                val walk = recovered.finish(recovered.lastRecordedAtEpochMillis)
                // The point after a lost record starts a new piece of line.
                val after = entries.drop(damaged + 1).firstNotNullOfOrNull { (it as? WatchJournalEntry.Point)?.point }
                walk.points.firstOrNull { it.timestampEpochMillis == after?.timestampEpochMillis }?.let { point ->
                    if (walk.points.first() != point) assertThat(point.hasFlag(RecordingPointFlags.RESUMED)).isTrue()
                }
            }
        }
    }

    @Test
    fun aDamagedFirstRecordLeavesAJournalThatIsUnreadableNotEmpty() {
        val lines = bytesOf(recordedJournal(seed = 3L)).toMutableList()
        lines[0] = "{\"e\":#{\n".encodeToByteArray()

        assertThat(WatchJournalCodec.decode(ByteArray(0).plus(lines))).isEqualTo(WatchJournalRead.Unreadable)
    }

    @Test
    fun aRecordLostBetweenAPauseAndItsResumeKeepsThePauseAndEveryPointAfterIt() {
        val entries = recordedJournal(seed = 11L)
        val resumed = entries.indexOfFirst { it is WatchJournalEntry.Resumed }
        val paused = entries.indexOfFirst { it is WatchJournalEntry.Paused }
        val original = checkNotNull(WatchRecordingSession.replay(entries))

        for (lost in listOf(paused, resumed)) {
            val recovered = checkNotNull(
                WatchRecordingSession.replay(entries.toMutableList().also { it[lost] = WatchJournalEntry.Unreadable })
            )

            assertThat(recovered.pointCount).isEqualTo(original.pointCount)
            assertThat(recovered.distanceMeters).isAtMost(original.distanceMeters + 1e-6)
            assertThat(recovered.activeMillisAt(original.lastRecordedAtEpochMillis))
                .isAtMost(original.activeMillisAt(original.lastRecordedAtEpochMillis))
        }
    }

    /** [line] damaged in place, its newline kept: a bad block, never a torn write. */
    private fun garble(line: ByteArray, random: Random): ByteArray {
        val damaged = line.copyOf()
        val at = random.nextInt(damaged.size - 1)
        damaged[at] = '#'.code.toByte()
        damaged[minOf(at + 1, damaged.size - 2)] = '{'.code.toByte()
        return damaged
    }

    private companion object {
        const val SEEDS = 20
    }
}
