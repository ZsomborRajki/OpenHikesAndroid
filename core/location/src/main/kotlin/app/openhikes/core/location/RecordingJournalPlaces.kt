package app.openhikes.core.location

import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxWaypoint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrackJournalMetadata
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Optional, bounded waypoint copy, for the GPX file shared from a journal alone. A copy that is
 * missing, too large, invalidated by an edit, or unreadable leaves the route shareable without its
 * places. The journal drops it when its session is saved or discarded. All operations run under
 * [TrackJournal]'s file mutex.
 */
internal class RecordingJournalPlaces(directory: File) {
    private val file = File(directory, FILE_NAME)
    private val temporaryFile = File(directory, "$FILE_NAME.tmp")

    fun replace(
        hikeId: HikeId,
        places: List<GpxWaypoint>?,
        loadedMetadata: TrackJournalMetadata?,
        metadataFile: File
    ): Result<Boolean> = runCatching {
        val current = loadedMetadata ?: when (presenceOf(metadataFile)) {
            FilePresence.ABSENT -> return@runCatching false
            FilePresence.UNKNOWN -> throw IOException("Journal metadata cannot be looked up")
            FilePresence.PRESENT -> json.decodeFromString<TrackJournalMetadata>(metadataFile.readText())
        }
        if (current.sessionId != hikeId.value || current.isSettled) return@runCatching false
        if (places == null) clear() else write(current, places)
        true
    }

    /** A failure to create the optional copy leaves the new track journal usable on its own. */
    fun initialize(owner: TrackJournalMetadata) {
        runCatching {
            clear()
            write(owner, emptyList())
        }
    }

    fun read(owner: TrackJournalMetadata): List<GpxWaypoint>? = runCatching {
        val bytes = file.inputStream().use { it.readNBytes(MAX_BYTES + 1) }
        if (bytes.size > MAX_BYTES) return null
        json.decodeFromString<Snapshot>(bytes.toString(Charsets.UTF_8))
            .takeIf {
                it.sessionId == owner.sessionId &&
                    it.startedAtEpochMillis == owner.startedAtEpochMillis &&
                    it.places.size <= MAX_PLACES
            }
            ?.places
    }.getOrNull()

    fun write(owner: TrackJournalMetadata, places: List<GpxWaypoint>) {
        // The edit invalidated the previous copy first. A large snapshot stays unavailable rather
        // than being shared with only some of its waypoints.
        if (places.size > MAX_PLACES) return
        val snapshot = Snapshot(owner.sessionId, owner.startedAtEpochMillis, places)
        val bytes = json.encodeToString(snapshot).toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_BYTES) writeAtomicFile(file, bytes)
    }

    fun clear() {
        for (target in listOf(temporaryFile, file)) {
            if (presenceOf(target) != FilePresence.ABSENT) target.delete()
            if (presenceOf(target) != FilePresence.ABSENT) throw IOException("Could not remove waypoint snapshot")
        }
    }

    @Serializable
    private data class Snapshot(val sessionId: String, val startedAtEpochMillis: Long, val places: List<GpxWaypoint>)

    companion object {
        const val FILE_NAME = "recording-places.json"
        private const val MAX_PLACES = GpxImportLimits.STANDARD_MAX_PLACES
        private const val MAX_BYTES = 512 * 1024
        private val json = Json { ignoreUnknownKeys = true }
    }
}
