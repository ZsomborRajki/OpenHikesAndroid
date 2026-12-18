package app.openhikes.core.testing.android

import app.openhikes.core.data.KeepTileOutcome
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileUsage
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory [KeptTileStore] for Settings, hike screen and shell tests: every tile is one byte
 * array, claimed per hike as the real store claims it, with no disk.
 *
 * [failsReleases] makes every deletion fail, for a screen that must say so or carry on.
 */
class FakeKeptTileStore(usage: KeptTileUsage = KeptTileUsage(isMeasured = true)) : KeptTileStore {
    private val usageState = MutableStateFlow(usage)
    private val tiles = LinkedHashMap<KeptTileKey, ByteArray>()
    private val claims = LinkedHashMap<HikeId, MutableSet<KeptTileKey>>()
    private val released = LinkedHashSet<HikeId>()

    var failsReleases = false
    var clearCalls = 0
        private set
    val releasedHikes = mutableListOf<HikeId>()

    override val usage: StateFlow<KeptTileUsage> = usageState.asStateFlow()

    /** Sets what [usage] reports, for a screen showing kept amounts. */
    fun setUsage(usage: KeptTileUsage) {
        usageState.value = usage
    }

    override suspend fun load() = Unit

    override suspend fun read(key: KeptTileKey): ByteArray? = tiles[key]

    override fun isKept(key: KeptTileKey): Boolean = key in tiles

    override suspend fun keep(hikeId: HikeId, key: KeptTileKey, bytes: ByteArray?): KeepTileOutcome {
        if (hikeId in released) return KeepTileOutcome.REFUSED_RELEASED
        val held = claims.getOrPut(hikeId) { LinkedHashSet() }
        return when {
            key in held -> KeepTileOutcome.ALREADY_KEPT
            key !in tiles && bytes == null -> KeepTileOutcome.NEEDS_BYTES
            else -> {
                if (bytes != null && key !in tiles) tiles[key] = bytes
                held += key
                publish()
                KeepTileOutcome.KEPT
            }
        }
    }

    override suspend fun refresh(key: KeptTileKey, bytes: ByteArray) {
        if (key in tiles) tiles[key] = bytes
        publish()
    }

    override fun hasReleased(hikeId: HikeId): Boolean = hikeId in released

    override fun readmit(hikeId: HikeId) {
        released -= hikeId
    }

    override suspend fun releaseHike(hikeId: HikeId): Result<Unit> {
        if (failsReleases) return Result.failure(IOException("Release refused by the test"))
        released += hikeId
        releasedHikes += hikeId
        if (claims.remove(hikeId) == null) {
            val current = usageState.value
            usageState.value = current.copy(
                totalBytes = (current.totalBytes - current.bytes(hikeId)).coerceAtLeast(0L),
                tilesByHike = current.tilesByHike - hikeId,
                bytesByHike = current.bytesByHike - hikeId
            )
        } else {
            dropUnclaimed()
            publish(force = true)
        }
        return Result.success(Unit)
    }

    override suspend fun releaseOutside(hikeId: HikeId, corridor: KeptTileCorridor): Result<Unit> {
        if (failsReleases) return Result.failure(IOException("Release refused by the test"))
        claims[hikeId]?.removeAll { !corridor.contains(it) }
        dropUnclaimed()
        publish()
        return Result.success(Unit)
    }

    override suspend fun clear(): Result<Unit> {
        clearCalls += 1
        if (failsReleases) return Result.failure(IOException("Clear refused by the test"))
        tiles.clear()
        claims.clear()
        usageState.value = KeptTileUsage(isMeasured = true)
        return Result.success(Unit)
    }

    private fun dropUnclaimed() {
        val claimed = claims.values.flatten().toSet()
        tiles.keys.retainAll(claimed)
    }

    private fun publish(force: Boolean = false) {
        if (!force && tiles.isEmpty() && claims.values.all { it.isEmpty() }) return
        usageState.value = KeptTileUsage(
            totalBytes = tiles.values.sumOf { it.size.toLong() },
            tilesByHike = claims.filterValues { it.isNotEmpty() }.mapValues { it.value.size },
            bytesByHike = claims.mapValues { (_, keys) -> keys.sumOf { tiles[it]?.size?.toLong() ?: 0L } },
            bytesBySource = tiles.entries.groupBy { it.key.source }.mapValues { (_, entries) ->
                entries.sumOf { it.value.size.toLong() }
            },
            isMeasured = true
        )
    }
}
