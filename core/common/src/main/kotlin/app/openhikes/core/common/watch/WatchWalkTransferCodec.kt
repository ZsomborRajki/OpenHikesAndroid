package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkOffer
import app.openhikes.core.model.WatchWalkTransfer
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The messages that carry a stopped watch walk to the phone ([WatchWalkTransfer]): the offer, the
 * chunks, the phone's answers, and the phone's request to hear of waiting walks. Strict like
 * [WatchLinkCodec]: a message from a mismatched version, with a bad id or digest, a chunk of the
 * wrong size, or an index out of range is ignored.
 */
object WatchWalkTransferCodec {
    private const val SCHEMA_VERSION = 1
    private const val MAX_CONTROL_PAYLOAD_BYTES = 1024

    /** A chunk's message: [WatchWalkTransfer.CHUNK_BYTES] in Base64 and its envelope. */
    const val MAX_CHUNK_PAYLOAD_BYTES = WatchLinkCodec.MAX_TRAIL_PAYLOAD_BYTES

    private val json = Json { ignoreUnknownKeys = true }

    fun encodeOffer(offer: WatchWalkOffer): ByteArray = json.encodeToString(
        OfferWire(SCHEMA_VERSION, offer.walkId, offer.digest, offer.byteCount, offer.chunkCount)
    ).encodeToByteArray()

    fun decodeOffer(payload: ByteArray): WatchWalkOffer? = decodeControl<OfferWire>(payload)
        ?.takeIf { it.schemaVersion == SCHEMA_VERSION }
        ?.let { WatchWalkOffer(it.walkId, it.digest, it.byteCount, it.chunkCount) }
        ?.takeIf { it.isConsistent }

    fun encodeChunk(chunk: WatchWalkChunk): ByteArray = json.encodeToString(
        ChunkWire(
            schemaVersion = SCHEMA_VERSION,
            walkId = chunk.walkId,
            digest = chunk.digest,
            byteCount = chunk.byteCount,
            index = chunk.index,
            data = Base64.getEncoder().encodeToString(chunk.bytes)
        )
    ).encodeToByteArray()

    fun decodeChunk(payload: ByteArray): WatchWalkChunk? {
        if (payload.size > MAX_CHUNK_PAYLOAD_BYTES) return null
        val wire = runCatching { json.decodeFromString<ChunkWire>(payload.decodeToString()) }.getOrNull()
        val bytes = wire?.let { runCatching { Base64.getDecoder().decode(it.data) }.getOrNull() }
        val chunk = if (wire != null && bytes != null && wire.schemaVersion == SCHEMA_VERSION) {
            WatchWalkChunk(
                walkId = wire.walkId,
                digest = wire.digest,
                byteCount = wire.byteCount,
                index = wire.index,
                bytes = bytes
            )
        } else {
            null
        }
        return chunk?.takeIf { it.isConsistent }
    }

    fun encodeAnswer(answer: WatchWalkAnswer): ByteArray = json.encodeToString(
        AnswerWire(
            schemaVersion = SCHEMA_VERSION,
            walkId = answer.walkId,
            digest = answer.digest,
            kind = when (answer) {
                is WatchWalkAnswer.Next -> NEXT
                is WatchWalkAnswer.Stored -> STORED
                is WatchWalkAnswer.Unavailable -> UNAVAILABLE
                is WatchWalkAnswer.Rejected -> REJECTED
            },
            next = (answer as? WatchWalkAnswer.Next)?.index,
            phoneVersion = (answer as? WatchWalkAnswer.Rejected)?.phoneVersion
        )
    ).encodeToByteArray()

    fun decodeAnswer(payload: ByteArray): WatchWalkAnswer? {
        val wire = decodeControl<AnswerWire>(payload)?.takeIf {
            it.schemaVersion == SCHEMA_VERSION &&
                WatchWalk.isValidId(it.walkId) &&
                WatchWalkTransfer.isValidDigest(it.digest)
        } ?: return null
        return when (wire.kind) {
            NEXT -> wire.next?.takeIf { it >= 0 }?.let { WatchWalkAnswer.Next(wire.walkId, wire.digest, it) }
            STORED -> WatchWalkAnswer.Stored(wire.walkId, wire.digest)
            UNAVAILABLE -> WatchWalkAnswer.Unavailable(wire.walkId, wire.digest)
            REJECTED -> WatchWalkAnswer.Rejected(wire.walkId, wire.digest, wire.phoneVersion ?: 0L)
            else -> null
        }
    }

    /**
     * The phone, its app at [phoneVersion], asking the watch to offer whatever walks it is keeping
     * for it: a walk an earlier version of the phone's app rejected is offered again.
     */
    fun encodeWalkRequest(phoneVersion: Long): ByteArray =
        json.encodeToString(WalkRequestWire(SCHEMA_VERSION, phoneVersion)).encodeToByteArray()

    /** The phone app's version a walk request names, or `null` when [payload] is not one. */
    fun decodeWalkRequest(payload: ByteArray): Long? =
        decodeControl<WalkRequestWire>(payload)?.takeIf { it.schemaVersion == SCHEMA_VERSION }?.let {
            it.phoneVersion
                ?: 0L
        }

    private inline fun <reified T> decodeControl(payload: ByteArray): T? = if (payload.size >
        MAX_CONTROL_PAYLOAD_BYTES
    ) {
        null
    } else {
        runCatching { json.decodeFromString<T>(payload.decodeToString()) }.getOrNull()
    }

    private const val NEXT = "next"
    private const val STORED = "stored"
    private const val UNAVAILABLE = "unavailable"
    private const val REJECTED = "rejected"
}

@Serializable
private data class OfferWire(
    val schemaVersion: Int,
    val walkId: String,
    val digest: String,
    val byteCount: Int,
    val chunkCount: Int
)

@Serializable
private data class ChunkWire(
    val schemaVersion: Int,
    val walkId: String,
    val digest: String,
    val byteCount: Int,
    val index: Int,
    val data: String
)

@Serializable
private data class AnswerWire(
    val schemaVersion: Int,
    val walkId: String,
    val digest: String,
    val kind: String,
    val next: Int? = null,
    val phoneVersion: Long? = null
)

@Serializable
private data class WalkRequestWire(val schemaVersion: Int, val phoneVersion: Long? = null)
