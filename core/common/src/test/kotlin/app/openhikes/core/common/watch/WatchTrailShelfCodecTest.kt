package app.openhikes.core.common.watch

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.model.WatchTrailShelf
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchTrailShelfCodecTest {
    private fun trail(hikeId: String, sentAt: Long) = WatchTrail(
        hikeId = hikeId,
        title = "Trail $hikeId",
        points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.01, 8.0)),
        pauseIndices = emptyList(),
        junctions = emptyList(),
        lengthMeters = 1_112.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = sentAt
    )

    @Test
    fun theShelfAndItsRemovalsReadBackAsWritten() {
        val shelf = WatchTrailShelf()
            .accept(trail("a", 10L), 0L).first
            .accept(trail("b", 20L), 0L).first
            .remove("a", nowEpochMillis = 30L)

        assertThat(WatchTrailShelfCodec.decode(WatchTrailShelfCodec.encode(shelf))).isEqualTo(shelf)
    }

    @Test
    fun aFileThatDoesNotReadWholeIsNoShelf() {
        val bytes = WatchTrailShelfCodec.encode(WatchTrailShelf().accept(trail("a", 10L), 0L).first)

        assertThat(WatchTrailShelfCodec.decode(bytes.copyOf(bytes.size / 2))).isNull()
        assertThat(
            WatchTrailShelfCodec.decode(bytes.decodeToString().replace("46.01", "146.01").encodeToByteArray())
        ).isNull()
    }
}
