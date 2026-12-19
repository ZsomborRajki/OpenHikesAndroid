package app.openhikes.core.testing.android

import app.openhikes.core.data.KeepTileOutcome
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.KeptTileCorridor
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileRefusal
import app.openhikes.core.model.KeptTileUsage
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory [KeptTileStore] for Settings, hike screen and shell tests: every tile is one byte
 * array, claimed per hike as the real store claims it, with no disk.
 *
 * [quotaLimit] stands in for each allowance's size, so a test reaches "full" with a few tiles: a new
 * tile the allowance has no room for is refused and remembered for its hike, as the real store
 * remembers it, until the hike keeps it or lets go of it.
 *
 * [failsReleases] makes every deletion fail, for a screen that must say so or carry on.
 */
@Suppress("TooManyFunctions") // KeptTileStore's surface, plus the allowance arithmetic the real store does.
class FakeKeptTileStore(
    usage: KeptTileUsage = KeptTileUsage(isMeasured = true),
    private val quotaLimit: (KeptTileQuota) -> Long = { it.byteLimit }
) : KeptTileStore {
    private val usageState = MutableStateFlow(usage)
    private val tiles = LinkedHashMap<KeptTileKey, ByteArray>()
    private val claims = LinkedHashMap<HikeId, MutableSet<KeptTileKey>>()
    private val refused = LinkedHashMap<HikeId, MutableMap<KeptTileKey, Long>>()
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
        val outcome = when {
            key in held -> KeepTileOutcome.ALREADY_KEPT
            key !in tiles && bytes == null -> KeepTileOutcome.NEEDS_BYTES
            key !in tiles && bytes != null && hasNoRoomFor(key, bytes) -> KeepTileOutcome.REFUSED_BY_QUOTA
            else -> KeepTileOutcome.KEPT
        }
        if (outcome == KeepTileOutcome.KEPT) {
            if (bytes != null && key !in tiles) tiles[key] = bytes
            held += key
            refused[hikeId]?.remove(key)
            publish()
        } else if (outcome == KeepTileOutcome.REFUSED_BY_QUOTA && bytes != null) {
            refused.getOrPut(hikeId) { LinkedHashMap() }[key] = bytes.size.toLong()
            publish(force = true)
        }
        return outcome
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
        val hadRefusals = refused.remove(hikeId) != null
        if (claims.remove(hikeId) == null && !hadRefusals) {
            val current = usageState.value
            usageState.value = current.copy(
                totalBytes = (current.totalBytes - current.bytes(hikeId)).coerceAtLeast(0L),
                tilesByHike = current.tilesByHike - hikeId,
                bytesByHike = current.bytesByHike - hikeId,
                refusedByHike = current.refusedByHike - hikeId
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
        refused[hikeId]?.keys?.removeAll { !corridor.contains(it) }
        dropUnclaimed()
        publish()
        return Result.success(Unit)
    }

    override suspend fun clear(): Result<Unit> {
        clearCalls += 1
        if (failsReleases) return Result.failure(IOException("Clear refused by the test"))
        tiles.clear()
        claims.clear()
        refused.clear()
        usageState.value = KeptTileUsage(isMeasured = true)
        return Result.success(Unit)
    }

    private fun hasNoRoomFor(key: KeptTileKey, bytes: ByteArray): Boolean {
        val quota = key.source.quota ?: return false
        return bytesUnder(quota) + bytes.size > quotaLimit(quota)
    }

    private fun bytesUnder(quota: KeptTileQuota): Long =
        tiles.entries.filter { it.key.source.quota == quota }.sumOf { it.value.size.toLong() }

    /** As the real store sums up what [hikeId] misses under [quota] against the room left now. */
    private fun refusalOf(hikeId: HikeId, quota: KeptTileQuota, missing: Map<KeptTileKey, Long>): KeptTileRefusal {
        val used = bytesUnder(quota)
        val own = claims[hikeId].orEmpty()
            .filter { it.source.quota == quota }
            .sumOf { tiles[it]?.size?.toLong() ?: 0L }
        return KeptTileRefusal.of(
            missing = missing,
            roomBytes = quotaLimit(quota) - used,
            isOnDevice = tiles::containsKey,
            othersHoldTiles = used > own
        )
    }

    private fun dropUnclaimed() {
        val claimed = claims.values.flatten().toSet()
        tiles.keys.retainAll(claimed)
    }

    private fun publish(force: Boolean = false) {
        val nothingHeld = tiles.isEmpty() && claims.values.all { it.isEmpty() } && refused.values.all { it.isEmpty() }
        if (!force && nothingHeld) return
        usageState.value = KeptTileUsage(
            totalBytes = tiles.values.sumOf { it.size.toLong() },
            tilesByHike = claims.filterValues { it.isNotEmpty() }.mapValues { it.value.size },
            bytesByHike = claims.mapValues { (_, keys) -> keys.sumOf { tiles[it]?.size?.toLong() ?: 0L } },
            bytesBySource = tiles.entries.groupBy { it.key.source }.mapValues { (_, entries) ->
                entries.sumOf { it.value.size.toLong() }
            },
            isMeasured = true,
            refusedByHike = refused
                .mapValues { (hikeId, held) ->
                    KeptTileQuota.entries.associateWith { quota -> held.filterKeys { it.source.quota == quota } }
                        .filterValues { it.isNotEmpty() }
                        .mapValues { (quota, missing) -> refusalOf(hikeId, quota, missing) }
                }
                .filterValues { it.isNotEmpty() }
        )
    }
}
