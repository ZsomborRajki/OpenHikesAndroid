package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchWalkTransferTest {
    private val digest = "a".repeat(64)

    @Test
    fun chunksAreWholeThenWhatIsLeft() {
        val byteCount = WatchWalkTransfer.CHUNK_BYTES * 2 + 10

        assertThat(WatchWalkTransfer.chunkCount(byteCount)).isEqualTo(3)
        assertThat(WatchWalkTransfer.chunkSize(byteCount, 0)).isEqualTo(WatchWalkTransfer.CHUNK_BYTES)
        assertThat(WatchWalkTransfer.chunkSize(byteCount, 2)).isEqualTo(10)
        assertThat(WatchWalkTransfer.chunkCount(WatchWalkTransfer.CHUNK_BYTES)).isEqualTo(1)
        assertThat(WatchWalkTransfer.chunkCount(1)).isEqualTo(1)
    }

    @Test
    fun anOfferMustAddUp() {
        assertThat(WatchWalkOffer("walk-1", digest, 100, 1).isConsistent).isTrue()
        assertThat(WatchWalkOffer("walk-1", digest, 100, 2).isConsistent).isFalse()
        assertThat(WatchWalkOffer("walk-1", digest, 0, 0).isConsistent).isFalse()
        assertThat(WatchWalkOffer("walk-1", digest, WatchWalkTransfer.MAX_WALK_BYTES + 1, 342).isConsistent).isFalse()
        assertThat(WatchWalkOffer("../x", digest, 100, 1).isConsistent).isFalse()
        assertThat(WatchWalkOffer("walk-1", "A".repeat(64), 100, 1).isConsistent).isFalse()
        assertThat(WatchWalkOffer("walk-1", "a".repeat(63), 100, 1).isConsistent).isFalse()
    }

    @Test
    fun aChunkMustBeAsLongAsItsPlaceSays() {
        val byteCount = WatchWalkTransfer.CHUNK_BYTES + 10

        assertThat(WatchWalkChunk("walk-1", digest, byteCount, 1, ByteArray(10)).isConsistent).isTrue()
        assertThat(WatchWalkChunk("walk-1", digest, byteCount, 1, ByteArray(11)).isConsistent).isFalse()
        assertThat(WatchWalkChunk("walk-1", digest, byteCount, 2, ByteArray(10)).isConsistent).isFalse()
        assertThat(WatchWalkChunk("walk-1", digest, byteCount, -1, ByteArray(10)).isConsistent).isFalse()
        assertThat(WatchWalkChunk("walk-1", digest, byteCount, 0, ByteArray(10)).isConsistent).isFalse()
    }

    @Test
    fun retriesWaitAMinuteThenDoubleToHalfAnHour() {
        val waits = (1..8).map { WatchWalkRetryPolicy.delayMillis(it) / 1000L }

        assertThat(waits).containsExactly(60L, 120L, 240L, 480L, 960L, 1800L, 1800L, 1800L).inOrder()
        assertThat(WatchWalkRetryPolicy.delayMillis(0)).isEqualTo(60_000L)
    }
}
