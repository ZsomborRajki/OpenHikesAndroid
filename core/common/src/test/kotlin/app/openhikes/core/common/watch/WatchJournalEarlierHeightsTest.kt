package app.openhikes.core.common.watch

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.WatchJournalEntry
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A watch journal begun by an app version that recorded heights above the ellipsoid. */
class WatchJournalEarlierHeightsTest {
    private val earlier =
        """
        {"e":"began","v":1,"walkId":"walk-1","at":1000}
        {"e":"point","p":{"la":47.0,"lo":19.0,"t":6000,"a":4.0,"e":545.0}}
        {"e":"paused","at":7000}
        {"e":"resumed","at":8000}
        {"e":"point","p":{"la":47.001,"lo":19.0,"t":9000,"a":4.0,"e":546.0}}

        """.trimIndent().encodeToByteArray()

    private fun heights(journal: ByteArray): List<Double?> {
        val read = WatchJournalCodec.decode(journal) { point -> point.elevationMeters?.minus(45.0) }
        return (read as WatchJournalRead.Entries).entries
            .filterIsInstance<WatchJournalEntry.Point>()
            .map { it.point.elevationMeters }
    }

    @Test
    fun itsPointsAreConvertedAndThoseThisVersionAddsAreNot() {
        val added = listOf(
            WatchJournalEntry.Paused(9_000L),
            WatchJournalEntry.Resumed(20_000L),
            WatchJournalEntry.Point(RecordingPoint(47.002, 19.0, 21_000L, 4.0, elevationMeters = 502.0))
        ).map(WatchJournalCodec::encodeLine).fold(ByteArray(0), ByteArray::plus)

        assertThat(heights(earlier)).containsExactly(500.0, 501.0).inOrder()
        assertThat(heights(earlier + added)).containsExactly(500.0, 501.0, 502.0).inOrder()
    }

    @Test
    fun aWalkThisVersionBeganKeepsItsHeights() {
        val journal = WatchJournalCodec.encodeLine(WatchJournalEntry.Began("walk-1", 1_000L, null)) +
            WatchJournalCodec.encodeLine(
                WatchJournalEntry.Point(RecordingPoint(47.0, 19.0, 6_000L, 4.0, elevationMeters = 500.0))
            )

        assertThat(heights(journal)).containsExactly(500.0)
    }
}
