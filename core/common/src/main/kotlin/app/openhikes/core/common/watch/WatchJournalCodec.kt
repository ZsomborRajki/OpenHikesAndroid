package app.openhikes.core.common.watch

import app.openhikes.core.model.HikeClockMark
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
     * The records the file holds, the first being [WatchJournalEntry.Began], each in its place: a
     * whole line that does not read is [WatchJournalEntry.Unreadable], counted in [skippedRecords],
     * and costs that line alone. [tornTailBytes] are the bytes after the last newline, a line the
     * process died while writing, which is left out. Nothing here changes the file.
     */
    class Entries(val entries: List<WatchJournalEntry>, val skippedRecords: Int = 0, val tornTailBytes: Int = 0) :
        WatchJournalRead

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
 * Every record is read on its own. A line torn by a process that died mid-write, or a dead battery,
 * has no newline yet and is left out; a whole line that does not read (a damaged block, or a kind a
 * later version wrote) is kept in place as [WatchJournalEntry.Unreadable], and every record after
 * it still counts. A point reads back by [WatchWalk.isValidPoint], the very rule the watch kept it
 * by, and every other value is checked as the link checks it (a bounded id and trail name), so a
 * damaged file can never put an impossible point into a hike.
 *
 * Heights are above sea level. A version before that wrote them above the WGS84 ellipsoid, and its
 * journal may be carried on by this one, so each start and each resume says which the points after it
 * have: no version writes a point before one of its own.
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

    /** [entry] as one line, newline included. [WatchJournalEntry.Unreadable] is never written. */
    fun encodeLine(entry: WatchJournalEntry): ByteArray {
        require(entry != WatchJournalEntry.Unreadable) { "An unreadable record is only ever read" }
        return (json.encodeToString(entry.toWire()) + "\n").encodeToByteArray()
    }

    /**
     * Reads a journal. [heightOfEarlierVersion] gives the height above sea level of a point written with
     * one above the ellipsoid; `null` leaves it out.
     */
    fun decode(bytes: ByteArray, heightOfEarlierVersion: (RecordingPoint) -> Double? = { null }): WatchJournalRead {
        val entries = ArrayList<WatchJournalEntry>()
        var skipped = 0
        var lineStart = 0
        var lineEnd = bytes.indexOf(NEWLINE, from = lineStart)
        var opened = true
        val lines = LineReader(heightOfEarlierVersion)
        while (lineEnd >= 0 && opened) {
            // An empty line is the newline a write put after a torn tail: no record at all.
            if (lineEnd > lineStart) {
                val entry = lines.read(bytes.decodeToString(lineStart, lineEnd))
                when {
                    // Began opens the journal, and only it does: a journal without one is no walk.
                    entries.isEmpty() -> if (entry is WatchJournalEntry.Began) entries += entry else opened = false
                    entry == null || entry is WatchJournalEntry.Began -> {
                        entries += WatchJournalEntry.Unreadable
                        skipped += 1
                    }
                    else -> entries += entry
                }
            }
            if (opened) {
                lineStart = lineEnd + 1
                lineEnd = bytes.indexOf(NEWLINE, from = lineStart)
            }
        }
        return if (entries.isEmpty() && bytes.any { it != NEWLINE }) {
            WatchJournalRead.Unreadable
        } else {
            WatchJournalRead.Entries(entries, skipped, tornTailBytes = bytes.size - lineStart)
        }
    }

    /** Reads the lines of one journal in their order, with every height above sea level. */
    private class LineReader(private val heightOfEarlierVersion: (RecordingPoint) -> Double?) {
        private var isAboveSeaLevel = false

        fun read(line: String): WatchJournalEntry? {
            val wire = runCatching { json.decodeFromString<EntryWire>(line) }.getOrNull() ?: return null
            if (wire.kind == BEGAN || wire.kind == RESUMED) isAboveSeaLevel = wire.isAboveSeaLevel
            val entry = wire.toModel()
            return if (entry is WatchJournalEntry.Point && !isAboveSeaLevel) {
                entry.copy(point = entry.point.copy(elevationMeters = heightOfEarlierVersion(entry.point)))
            } else {
                entry
            }
        }
    }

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
            trailName = trailName,
            clockMark = clockMark,
            isAboveSeaLevel = true
        )
        is WatchJournalEntry.Point -> EntryWire(
            kind = POINT,
            point = WalkPointWire.from(point),
            clockMark = clockMark
        )
        is WatchJournalEntry.Paused -> EntryWire(kind = PAUSED, at = atEpochMillis)
        is WatchJournalEntry.AutoPaused -> EntryWire(kind = AUTO_PAUSED, at = sinceEpochMillis)
        is WatchJournalEntry.Resumed -> EntryWire(
            kind = RESUMED,
            at = atEpochMillis,
            clockMark = clockMark,
            isAboveSeaLevel = true
        )
        WatchJournalEntry.Unreadable -> error("An unreadable record is only ever read")
    }

    private fun EntryWire.toModel(): WatchJournalEntry? {
        val at = at?.takeIf { it >= 0L }
        return when (kind) {
            BEGAN -> toBegan(at)
            POINT -> point?.toModel()?.let { WatchJournalEntry.Point(it, clockMark) }
            PAUSED -> at?.let(WatchJournalEntry::Paused)
            AUTO_PAUSED -> at?.let(WatchJournalEntry::AutoPaused)
            RESUMED -> at?.let { WatchJournalEntry.Resumed(it, clockMark) }
            else -> null
        }
    }

    private fun EntryWire.toBegan(at: Long?): WatchJournalEntry.Began? {
        val id = walkId?.takeIf { schemaVersion == SCHEMA_VERSION && WatchWalk.isValidId(it) }
        // A name too long reads as no name, which differs from the one written.
        val name = trailName?.takeIf { it.length <= MAX_TRAIL_NAME_CHARACTERS }
        return if (id != null && at != null && name == trailName) {
            WatchJournalEntry.Began(walkId = id, startedAtEpochMillis = at, trailName = name, clockMark = clockMark)
        } else {
            null
        }
    }

    private const val BEGAN = "began"
    private const val POINT = "point"
    private const val PAUSED = "paused"
    private const val AUTO_PAUSED = "autoPaused"
    private const val RESUMED = "resumed"
}

@Serializable
private data class EntryWire(
    @SerialName("e") val kind: String,
    @SerialName("v") val schemaVersion: Int? = null,
    val walkId: String? = null,
    val at: Long? = null,
    val trailName: String? = null,
    @SerialName("p") val point: WalkPointWire? = null,
    @SerialName("c") val clockMark: HikeClockMark? = null,
    @SerialName("h") val isAboveSeaLevel: Boolean = false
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
    /** The point, or `null` when it is not one a walk can carry ([WatchWalk.isValidPoint]). */
    fun toModel(): RecordingPoint? = RecordingPoint(
        latitude = latitude,
        longitude = longitude,
        timestampEpochMillis = timestampEpochMillis,
        horizontalAccuracyMeters = horizontalAccuracyMeters,
        elevationMeters = elevationMeters,
        courseDegrees = courseDegrees,
        speedMps = speedMps,
        flags = flags
    ).takeIf(WatchWalk::isValidPoint)

    companion object {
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
