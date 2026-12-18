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
 * of it through a transfer. Decoding checks what the journal checks, plus what a hike needs: points
 * in time order inside the walk's span, at most [WatchWalk.MAX_POINTS], and a bounded inflated
 * size, so a damaged or hostile file is refused whole rather than read in part.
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
        // One point that does not read makes the whole walk unreadable, never a walk with a gap.
        val points = wire?.points?.mapNotNull { it.toModel() }?.takeIf { it.size == wire.points.size }
        return if (wire != null && points != null && wire.isValid(points)) {
            WatchWalk(
                id = wire.id,
                startedAtEpochMillis = wire.startedAtEpochMillis,
                endedAtEpochMillis = wire.endedAtEpochMillis,
                trailName = wire.trailName,
                points = points
            )
        } else {
            null
        }
    }

    private fun WalkWire.isValid(points: List<RecordingPoint>): Boolean = schemaVersion == SCHEMA_VERSION &&
        WatchWalk.isValidId(id) &&
        startedAtEpochMillis >= 0L &&
        endedAtEpochMillis >= startedAtEpochMillis &&
        (trailName == null || trailName.length <= WatchJournalCodec.MAX_TRAIL_NAME_CHARACTERS) &&
        points.size <= WatchWalk.MAX_POINTS &&
        points.all { it.timestampEpochMillis in startedAtEpochMillis..endedAtEpochMillis } &&
        points.zipWithNext().all { (earlier, later) -> later.timestampEpochMillis > earlier.timestampEpochMillis }

    /** The SHA-256 of [bytes] in lower-case hex: what a transfer names the walk's bytes by. */
    fun digest(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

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
