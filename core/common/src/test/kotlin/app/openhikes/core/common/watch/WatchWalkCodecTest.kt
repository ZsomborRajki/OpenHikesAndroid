package app.openhikes.core.common.watch

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchWalk
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Test

class WatchWalkCodecTest {
    private val walk = WatchWalk(
        id = "2b1f0c4e-9a7d-4c3b-8e21-5f6a7b8c9d0e",
        startedAtEpochMillis = 1_000L,
        endedAtEpochMillis = 60_000L,
        trailName = "Ridge Loop",
        points = listOf(
            RecordingPoint(47.5, 19.05, 5_000L, 4.0, elevationMeters = 500.0),
            RecordingPoint(47.5001, 19.05, 10_000L, 4.0, elevationMeters = 501.0, courseDegrees = 0.0, speedMps = 1.1),
            RecordingPoint(47.51, 19.05, 50_000L, 6.0, flags = RecordingPointFlags.RESUMED)
        )
    )

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.encodeToByteArray()) }
        return out.toByteArray()
    }

    @Test
    fun aWalkReadsBackAsItWasWritten() {
        assertThat(WatchWalkCodec.decode(WatchWalkCodec.encode(walk))).isEqualTo(walk)
    }

    @Test
    fun theSameWalkEncodesToTheSameBytesAndDigest() {
        val first = WatchWalkCodec.encode(walk)
        val second = WatchWalkCodec.encode(walk)

        assertThat(WatchWalkCodec.digest(first)).isEqualTo(WatchWalkCodec.digest(second))
        assertThat(WatchWalkCodec.digest(first)).matches("[0-9a-f]{64}")
    }

    @Test
    fun theDigestIsSha256() {
        assertThat(WatchWalkCodec.digest("abc".encodeToByteArray()))
            .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    }

    @Test
    fun aPointOutOfOrderOrOutsideTheWalkCostsThatPointAndNeverTheWalk() {
        val afterTheEnd = walk.copy(endedAtEpochMillis = 20_000L)
        val repeated = walk.copy(points = walk.points + walk.points.last())

        assertThat(WatchWalkCodec.decode(WatchWalkCodec.encode(afterTheEnd))?.points)
            .containsExactlyElementsIn(walk.points.take(2))
            .inOrder()
        assertThat(WatchWalkCodec.decode(WatchWalkCodec.encode(repeated))).isEqualTo(walk)
    }

    @Test
    fun aPointThatDoesNotReadCostsThatPointAndNeverTheWalk() {
        val walking = (0 until 5).map { index ->
            RecordingPoint(47.5 + index * 0.00005, 19.05, 5_000L + index * 5_000L, 4.0)
        }
        val unreadable = walking[2].copy(courseDegrees = 360.0)
        val sent = walk.copy(endedAtEpochMillis = 30_000L, points = walking.take(2) + unreadable + walking.drop(3))

        val read = checkNotNull(WatchWalkCodec.decode(WatchWalkCodec.encode(sent)))

        // Ten seconds at a walking pace either side of the lost point, and still a break: the point
        // lost may have been the one that carried a pause's break.
        assertThat(read.points)
            .containsExactlyElementsIn(walking.take(2) + WatchWalk.breakAt(walking[3]) + walking.drop(4))
            .inOrder()
    }

    @Test
    fun theGapALostPointLeavesIsABreakInTheLine() {
        val before = RecordingPoint(47.5, 19.05, 5_000L, 4.0)
        val lost = RecordingPoint(47.5, 19.05, 10_000L, -1.0)
        val farAway = RecordingPoint(47.6, 19.05, 15_000L, 4.0)
        val sent = walk.copy(endedAtEpochMillis = 20_000L, points = listOf(before, lost, farAway))

        val read = checkNotNull(WatchWalkCodec.decode(WatchWalkCodec.encode(sent)))

        assertThat(read.points.map { it.hasFlag(RecordingPointFlags.RESUMED) }).containsExactly(false, true).inOrder()
    }

    @Test
    fun aTrailNameTooLongCostsTheNameAndNotTheWalk() {
        val named = walk.copy(trailName = "x".repeat(WatchJournalCodec.MAX_TRAIL_NAME_CHARACTERS + 1))

        assertThat(WatchWalkCodec.decode(WatchWalkCodec.encode(named))).isEqualTo(walk.copy(trailName = null))
    }

    @Test
    fun aDamagedOrForeignFileIsNoWalk() {
        val bytes = WatchWalkCodec.encode(walk)
        val cut = bytes.copyOf(bytes.size / 2)

        assertThat(WatchWalkCodec.decode(cut)).isNull()
        assertThat(WatchWalkCodec.decode(ByteArray(0))).isNull()
        assertThat(WatchWalkCodec.decode("not gzip".encodeToByteArray())).isNull()
        assertThat(
            WatchWalkCodec.decode(
                gzip("""{"schemaVersion":2,"id":"a","startedAtEpochMillis":0,"endedAtEpochMillis":0,"points":[]}""")
            )
        )
            .isNull()
        assertThat(
            WatchWalkCodec.decode(
                gzip("""{"schemaVersion":1,"id":"../a","startedAtEpochMillis":0,"endedAtEpochMillis":0,"points":[]}""")
            )
        )
            .isNull()
    }

    @Test
    fun aFileThatInflatesPastAnyWalkIsRefused() {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gzip ->
            val zeros = ByteArray(1024 * 1024)
            repeat(70) { gzip.write(zeros) }
        }

        assertThat(WatchWalkCodec.decode(out.toByteArray())).isNull()
    }
}
