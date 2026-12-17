package app.openhikes.core.common.watch

import app.openhikes.core.model.RemovedWatchTrail
import app.openhikes.core.model.WatchTrailShelf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The watch's file of kept trails: each trail in the link's own strict form ([TrailWire]), so a
 * trail is read from disk by the same rules it was read off the link with, and the removals that
 * hold late copies back. A file that does not read whole is an empty shelf: the phone can send
 * the trails again.
 */
object WatchTrailShelfCodec {
    private const val SCHEMA_VERSION = 1
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(shelf: WatchTrailShelf): ByteArray = json.encodeToString(
        ShelfWire(
            schemaVersion = SCHEMA_VERSION,
            trails = shelf.trails.map { it.toWire(isRefresh = false) },
            removed = shelf.removed.map { RemovedWire(it.hikeId, it.sentAtEpochMillis, it.removedAtEpochMillis) }
        )
    ).encodeToByteArray()

    fun decode(bytes: ByteArray): WatchTrailShelf? {
        val wire = runCatching { json.decodeFromString<ShelfWire>(bytes.decodeToString()) }.getOrNull()
        if (wire == null || wire.schemaVersion != SCHEMA_VERSION) return null
        val trails = wire.trails.map { it.toModel() ?: return null }
        if (trails.size > WatchTrailShelf.CAPACITY || wire.removed.size > WatchTrailShelf.CAPACITY) return null
        return WatchTrailShelf(
            trails = trails,
            removed = wire.removed.map { RemovedWatchTrail(it.hikeId, it.sentAtEpochMillis, it.removedAtEpochMillis) }
        )
    }
}

@Serializable
private data class ShelfWire(
    val schemaVersion: Int,
    val trails: List<TrailWire> = emptyList(),
    val removed: List<RemovedWire> = emptyList()
)

@Serializable
private data class RemovedWire(val hikeId: String, val sentAtEpochMillis: Long, val removedAtEpochMillis: Long)
