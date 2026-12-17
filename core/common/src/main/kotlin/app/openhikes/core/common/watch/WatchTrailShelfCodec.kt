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
            ?.takeIf {
                it.schemaVersion == SCHEMA_VERSION &&
                    it.trails.size <= WatchTrailShelf.CAPACITY &&
                    it.removed.size <= WatchTrailShelf.CAPACITY
            }
        val trails = wire?.trails?.map { it.toModel() }
        return if (wire == null || trails == null || trails.any { it == null }) {
            null
        } else {
            WatchTrailShelf(
                trails = trails.filterNotNull(),
                removed = wire.removed.map { removed ->
                    RemovedWatchTrail(removed.hikeId, removed.sentAtEpochMillis, removed.removedAtEpochMillis)
                }
            )
        }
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
