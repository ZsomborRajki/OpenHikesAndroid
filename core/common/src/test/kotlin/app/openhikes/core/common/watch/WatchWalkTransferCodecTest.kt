package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkTransfer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchWalkTransferCodecTest {
    private val digest = "0123456789abcdef".repeat(4)
    private val byteCount = WatchWalkTransfer.CHUNK_BYTES + 100

    @Test
    fun anOfferCrossesIntact() {
        val offer = WatchWalkOffer("walk-1", digest, byteCount, 2)

        assertThat(WatchWalkTransferCodec.decodeOffer(WatchWalkTransferCodec.encodeOffer(offer))).isEqualTo(offer)
    }

    @Test
    fun anOfferThatDoesNotAddUpIsIgnored() {
        val wrongCount = WatchWalkOffer("walk-1", digest, byteCount, 3)

        assertThat(WatchWalkTransferCodec.decodeOffer(WatchWalkTransferCodec.encodeOffer(wrongCount))).isNull()
        assertThat(WatchWalkTransferCodec.decodeOffer("{}".encodeToByteArray())).isNull()
    }

    @Test
    fun aFullChunkFitsTheLinksMessageBudget() {
        val chunk =
            WatchWalkChunk("walk-1", digest, byteCount, 0, ByteArray(WatchWalkTransfer.CHUNK_BYTES) { it.toByte() })

        val payload = WatchWalkTransferCodec.encodeChunk(chunk)
        val decoded = WatchWalkTransferCodec.decodeChunk(payload)!!

        assertThat(payload.size).isAtMost(WatchWalkTransferCodec.MAX_CHUNK_PAYLOAD_BYTES)
        assertThat(decoded.index).isEqualTo(0)
        assertThat(decoded.bytes).isEqualTo(chunk.bytes)
        assertThat(decoded.offer).isEqualTo(WatchWalkOffer("walk-1", digest, byteCount, 2))
    }

    @Test
    fun aChunkOfTheWrongSizeIsIgnored() {
        val short = WatchWalkChunk("walk-1", digest, byteCount, 1, ByteArray(99))

        assertThat(WatchWalkTransferCodec.decodeChunk(WatchWalkTransferCodec.encodeChunk(short))).isNull()
    }

    @Test
    fun everyAnswerCrossesIntact() {
        val answers = listOf(
            WatchWalkAnswer.Next("walk-1", digest, 3),
            WatchWalkAnswer.Stored("walk-1", digest),
            WatchWalkAnswer.Unavailable("walk-1", digest),
            WatchWalkAnswer.Rejected("walk-1", digest, phoneVersion = 1_204L)
        )

        answers.forEach { answer ->
            assertThat(
                WatchWalkTransferCodec.decodeAnswer(WatchWalkTransferCodec.encodeAnswer(answer))
            ).isEqualTo(answer)
        }
    }

    @Test
    fun anAnswerWithABadIdOrDigestIsIgnored() {
        val badId = WatchWalkTransferCodec.encodeAnswer(WatchWalkAnswer.Stored("../x", digest))
        val badDigest = WatchWalkTransferCodec.encodeAnswer(WatchWalkAnswer.Stored("walk-1", "nope"))

        assertThat(WatchWalkTransferCodec.decodeAnswer(badId)).isNull()
        assertThat(WatchWalkTransferCodec.decodeAnswer(badDigest)).isNull()
    }

    @Test
    fun theRequestIsRecognizedAndNothingElseIs() {
        assertThat(
            WatchWalkTransferCodec.decodeWalkRequest(WatchWalkTransferCodec.encodeWalkRequest(42L))
        ).isEqualTo(42L)
        assertThat(WatchWalkTransferCodec.decodeWalkRequest("{}".encodeToByteArray())).isNull()
        assertThat(WatchWalkTransferCodec.decodeWalkRequest(ByteArray(0))).isNull()
    }
}
