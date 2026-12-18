package app.openhikes.core.common.watch

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchWalk
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a journal file held when it was read.
 */
sealed interface WatchJournalRead {
    /**
     * The entries the file holds whole, the first being [WatchJournalEntry.Began]. [validByteCount]
     * is where they end: anything after it is a line the process died while writing (a torn tail),
     * which the watch cuts off before it appends again.
     */
    class Entries(val entries: List<WatchJournalEntry>, val validByteCount: Int) : WatchJournalRead

    /**
     * The file has bytes but no readable start. Not the same as no journal: the walk may be in
     * there, so the watch holds Start until the hiker tries again or discards it.
     */
    data object Unreadable : WatchJournalRead
}

/**
 * The watch's recording journal as JSON lines: one [WatchJournalEntry] a line, each line ended
 * by a newline, appended as the entry happens.
 *
 * Reading stops at the first line that is not whole and readable, so a line torn by a process that
 * died mid-write, or a dead battery, costs that line and nothing before it. Every value is checked
 * as the link checks it (finite coordinates on the globe, a bounded id and trail name), so a damaged
 * file can never put an impossible point into a hike.
 */
object WatchJournalCodec {
    private const val SCHEMA_VERSION = 1
    private const val NEWLINE = '\n'.code.toByte()

    /** The longest trail name kept, in characters; the phone bounds the title further. */
    const val MAX_TRAIL_NAME_CHARACTERS = 512

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** [entry] as one line, newline included. */
    fun encodeLine(entry: WatchJournalEntry): ByteArray =
        (json.encodeToString(entry.toWire()) + "\n").encodeToByteArray()

    fun decode(bytes: ByteArray): WatchJournalRead {
        val entries = ArrayList<WatchJournalEntry>()
        var lineStart = 0
        var validByteCount = 0
        while (lineStart < bytes.size) {
            val lineEnd = bytes.indexOf(NEWLINE, from = lineStart)
            val entry = (if (lineEnd < 0) null else decodeLine(bytes.decodeToString(lineStart, lineEnd)))
                // Began opens the journal, and only it does.
                ?.takeIf { entries.isEmpty() == (it is WatchJournalEntry.Began) }
                ?: break
            entries += entry
            lineStart = lineEnd + 1
            validByteCount = lineStart
        }
        return if (entries.isEmpty() && bytes.isNotEmpty()) {
            WatchJournalRead.Unreadable
        } else {
            WatchJournalRead.Entries(entries, validByteCount)
        }
    }

    private fun decodeLine(line: String): WatchJournalEntry? =
        runCatching { json.decodeFromString<EntryWire>(line) }.getOrNull()?.toModel()

    private fun ByteArray.indexOf(byte: Byte, from: Int): Int {
        for (index in from until size) if (this[index] == byte) return index
        return -1
    }

    private fun WatchJournalEntry.toWire(): EntryWire = when (this) {
        is WatchJournalEntry.Began -> EntryWire(
            kind = BEGAN,
            schemaVersion = SCHEMA_VERSION,
            walkId = walkId,
            at = startedAtEpochMillis,
            trailName = trailName
        )
        is WatchJournalEntry.Point -> EntryWire(kind = POINT, point = WalkPointWire.from(point))
        is WatchJournalEntry.Paused -> EntryWire(kind = PAUSED, at = atEpochMillis)
        is WatchJournalEntry.Resumed -> EntryWire(kind = RESUMED, at = atEpochMillis)
    }

    private fun EntryWire.toModel(): WatchJournalEntry? {
        val at = at?.takeIf { it >= 0L }
        return when (kind) {
            BEGAN -> toBegan(at)
            POINT -> point?.toModel()?.let(WatchJournalEntry::Point)
            PAUSED -> at?.let(WatchJournalEntry::Paused)
            RESUMED -> at?.let(WatchJournalEntry::Resumed)
            else -> null
        }
    }

    private fun EntryWire.toBegan(at: Long?): WatchJournalEntry.Began? {
        val id = walkId?.takeIf { schemaVersion == SCHEMA_VERSION && WatchWalk.isValidId(it) }
        // A name too long reads as no name, which differs from the one written.
        val name = trailName?.takeIf { it.length <= MAX_TRAIL_NAME_CHARACTERS }
        return if (id != null && at != null && name == trailName) {
            WatchJournalEntry.Began(walkId = id, startedAtEpochMillis = at, trailName = name)
        } else {
            null
        }
    }

    private const val BEGAN = "began"
    private const val POINT = "point"
    private const val PAUSED = "paused"
    private const val RESUMED = "resumed"
}

@Serializable
private data class EntryWire(
    @SerialName("e") val kind: String,
    @SerialName("v") val schemaVersion: Int? = null,
    val walkId: String? = null,
    val at: Long? = null,
    val trailName: String? = null,
    @SerialName("p") val point: WalkPointWire? = null
)

/**
 * One kept fix, as both the journal and the walk sent to the phone carry it. Short names: a long
 * walk is thousands of them.
 */
@Serializable
internal data class WalkPointWire(
    @SerialName("la") val latitude: Double,
    @SerialName("lo") val longitude: Double,
    @SerialName("t") val timestampEpochMillis: Long,
    @SerialName("a") val horizontalAccuracyMeters: Double,
    @SerialName("e") val elevationMeters: Double? = null,
    @SerialName("c") val courseDegrees: Double? = null,
    @SerialName("s") val speedMps: Double? = null,
    @SerialName("f") val flags: Int = 0
) {
    fun toModel(): RecordingPoint? = if (hasValidPlace() && hasValidReadings()) {
        RecordingPoint(
            latitude = latitude,
            longitude = longitude,
            timestampEpochMillis = timestampEpochMillis,
            horizontalAccuracyMeters = horizontalAccuracyMeters,
            elevationMeters = elevationMeters,
            courseDegrees = courseDegrees,
            speedMps = speedMps,
            flags = flags
        )
    } else {
        null
    }

    private fun hasValidPlace(): Boolean = latitude.isFinite() &&
        longitude.isFinite() &&
        latitude in MIN_LATITUDE..MAX_LATITUDE &&
        longitude in MIN_LONGITUDE..MAX_LONGITUDE &&
        timestampEpochMillis >= 0L

    private fun hasValidReadings(): Boolean = horizontalAccuracyMeters.isFinite() &&
        horizontalAccuracyMeters >= 0.0 &&
        elevationMeters?.isFinite() != false &&
        courseDegrees?.let { it.isFinite() && it >= 0.0 && it < FULL_TURN_DEGREES } != false &&
        speedMps?.let { it.isFinite() && it >= 0.0 } != false &&
        flags >= 0

    companion object {
        private const val MIN_LATITUDE = -90.0
        private const val MAX_LATITUDE = 90.0
        private const val MIN_LONGITUDE = -180.0
        private const val MAX_LONGITUDE = 180.0
        private const val FULL_TURN_DEGREES = 360.0

        fun from(point: RecordingPoint) = WalkPointWire(
            latitude = point.latitude,
            longitude = point.longitude,
            timestampEpochMillis = point.timestampEpochMillis,
            horizontalAccuracyMeters = point.horizontalAccuracyMeters,
            elevationMeters = point.elevationMeters,
            courseDegrees = point.courseDegrees,
            speedMps = point.speedMps,
            flags = point.flags
        )
    }
}
