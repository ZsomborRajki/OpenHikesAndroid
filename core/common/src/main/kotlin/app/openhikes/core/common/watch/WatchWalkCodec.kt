package app.openhikes.core.common.watch

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkTransfer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A stopped [WatchWalk] as the bytes the watch keeps on disk and the phone receives: gzipped JSON,
 * the points in the journal's own form ([WalkPointWire]).
 *
 * The bytes are fixed once the watch saves a walk, so their SHA-256 ([digest]) names one version
 * of it through a transfer.
 *
 * Decoding refuses only a walk that is not one: bytes that do not inflate within a bound or parse,
 * another schema, an id that cannot name it, an end before its start, or more than
 * [WatchWalk.MAX_POINTS] points. One point that does not read ([WatchWalk.isValidPoint], the rule
 * the watch kept it by), lies outside the walk's span, or is out of time order costs that point
 * alone, never the walk: the point after it is a break in the line ([WatchWalk.breakAt]), since the
 * one lost may have carried a pause's break. A trail name too long to keep costs the name.
 */
object WatchWalkCodec {
    private const val SCHEMA_VERSION = 1
    private const val READ_BUFFER_BYTES = 8 * 1024

    /** The most a walk may inflate to: [WatchWalk.MAX_POINTS] points at their longest, with room. */
    private const val MAX_INFLATED_BYTES = 64 * 1024 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun encode(walk: WatchWalk): ByteArray {
        val wire = WalkWire(
            schemaVersion = SCHEMA_VERSION,
            id = walk.id,
            startedAtEpochMillis = walk.startedAtEpochMillis,
            endedAtEpochMillis = walk.endedAtEpochMillis,
            trailName = walk.trailName,
            points = walk.points.map(WalkPointWire::from)
        )
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.encodeToString(wire).encodeToByteArray()) }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): WatchWalk? {
        val wire = bytes.takeIf { it.isNotEmpty() && it.size <= WatchWalkTransfer.MAX_WALK_BYTES }
            ?.let(::inflate)
            ?.let { runCatching { json.decodeFromString<WalkWire>(it.decodeToString()) }.getOrNull() }
            ?.takeIf { it.isWhole() }
            ?: return null
        return WatchWalk(
            id = wire.id,
            startedAtEpochMillis = wire.startedAtEpochMillis,
            endedAtEpochMillis = wire.endedAtEpochMillis,
            trailName = wire.trailName?.takeIf { it.length <= WatchJournalCodec.MAX_TRAIL_NAME_CHARACTERS },
            points = readablePoints(wire)
        )
    }

    private fun WalkWire.isWhole(): Boolean = schemaVersion == SCHEMA_VERSION &&
        WatchWalk.isValidId(id) &&
        startedAtEpochMillis >= 0L &&
        endedAtEpochMillis >= startedAtEpochMillis &&
        points.size <= WatchWalk.MAX_POINTS

    /** Every point that reads, in order and inside the walk's span; a point lost leaves a gap. */
    private fun readablePoints(wire: WalkWire): List<RecordingPoint> {
        val kept = ArrayList<RecordingPoint>(wire.points.size)
        var lostSinceLast = false
        for (candidate in wire.points) {
            val point = candidate.toModel()?.takeIf { point ->
                point.timestampEpochMillis in wire.startedAtEpochMillis..wire.endedAtEpochMillis &&
                    kept.lastOrNull()?.let { point.timestampEpochMillis > it.timestampEpochMillis } != false
            }
            if (point == null) {
                lostSinceLast = true
                continue
            }
            val previous = kept.lastOrNull()
            kept += if (lostSinceLast && previous != null) {
                WatchWalk.breakAt(point)
            } else {
                point
            }
            lostSinceLast = false
        }
        return kept
    }

    /** The SHA-256 of [bytes] in lower-case hex: what a transfer names the walk's bytes by. */
    fun digest(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /**
     * The SHA-256 of [walk]'s recorded contents (start time, trail name, and points), independent
     * of its [WatchWalk.id] and stop time so recovery after a restart derives the same id.
     */
    fun contentDigest(walk: WatchWalk): String {
        val lastPointTime = walk.points.lastOrNull()?.timestampEpochMillis ?: walk.startedAtEpochMillis
        val canonical = walk.copy(
            id = "0",
            endedAtEpochMillis = maxOf(walk.startedAtEpochMillis, lastPointTime)
        )
        return digest(encode(canonical))
    }

    /** The prefix shared by every derived id created for a divergent copy of [baseId]. */
    fun alternateIdPrefix(baseId: String): String = "${baseId.take(MAX_ALTERNATE_BASE_LENGTH)}-"

    /**
     * A valid, deterministic walk id for a divergent copy of [walk] when [baseId] is already
     * occupied by a different walk. Always differs from [baseId] and starts with
     * [alternateIdPrefix].
     */
    fun alternateId(baseId: String, walk: WatchWalk, attempt: Int = 0): String {
        val content = contentDigest(walk)
        val suffix = if (attempt == 0) {
            content.take(ALTERNATE_ID_SUFFIX_LENGTH)
        } else {
            digest("$content:$attempt".encodeToByteArray()).take(ALTERNATE_ID_SUFFIX_LENGTH)
        }
        val candidate = "${alternateIdPrefix(baseId)}$suffix"
        return if (candidate == baseId) alternateId(baseId, walk, attempt + 1) else candidate
    }

    private const val ALTERNATE_ID_SUFFIX_LENGTH = 16
    private const val MAX_ALTERNATE_BASE_LENGTH = WatchWalk.MAX_ID_LENGTH - 1 - ALTERNATE_ID_SUFFIX_LENGTH

    private fun inflate(bytes: ByteArray): ByteArray? = try {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(READ_BUFFER_BYTES)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_INFLATED_BYTES) return null
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    } catch (_: IOException) {
        null
    }
}

@Serializable
private data class WalkWire(
    val schemaVersion: Int,
    val id: String,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long,
    val trailName: String? = null,
    val points: List<WalkPointWire>
)
