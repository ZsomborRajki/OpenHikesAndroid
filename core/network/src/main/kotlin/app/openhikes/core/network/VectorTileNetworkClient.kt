package app.openhikes.core.network

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.RetryAfterParser
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.model.VectorTileSource
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Outcome of fetching a single MVT vector tile from `tiles.openhikes.app`.
 */
sealed interface VectorTileFetchResult {
    /**
     * [isOutdated] when the archive in use could not be asked and this is the copy an older one left.
     * Only then may [bytes] be empty, for ground the older archive had nothing on.
     */
    data class Tile(val bytes: ByteArray, val isOutdated: Boolean = false) : VectorTileFetchResult {
        override fun equals(other: Any?): Boolean = this === other ||
            (other is Tile && isOutdated == other.isOutdated && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + isOutdated.hashCode()
    }

    data object Missing : VectorTileFetchResult
    data object Unavailable : VectorTileFetchResult

    /** Not asked for: its archive failed before and is left alone for another [remainingMillis]. */
    data class Paused(val remainingMillis: Long) : VectorTileFetchResult
    data object Offline : VectorTileFetchResult
    data object Refused : VectorTileFetchResult
}

/** One tile of the archive [archiveName], and the name its copy is kept under, whatever the archive. */
private data class TileRequest(
    val url: String,
    val archiveUrl: String,
    val archiveName: String,
    val storedName: String,
    val onDeviceOnly: () -> Boolean
)

/** `null` where [this] has no tiles at all: extras below their shallowest zoom, or no extras. */
private fun VectorTileSource.requestFor(
    address: TileAddress,
    isExtras: Boolean,
    onDeviceOnly: () -> Boolean = { false }
): TileRequest? {
    val tile = dataTileFor(address)
    val place = "${tile.z}-${tile.x}-${tile.y}"
    val extrasUrl = extrasTileUrl(address)
    val extrasArchive = extras
    return when {
        !isExtras -> TileRequest(
            basemapTileUrl(address),
            basemapUrl,
            basemapArchiveName,
            "basemap-$place",
            onDeviceOnly
        )
        extrasArchive == null || extrasUrl == null -> null
        else -> TileRequest(
            extrasUrl,
            extrasArchive.archiveUrl,
            extrasArchive.archiveName,
            "extras-$place",
            onDeviceOnly
        )
    }
}

private fun VectorTileFetchResult?.bytesOrNull(): ByteArray? =
    if (this == VectorTileFetchResult.Missing) ByteArray(0) else (this as? VectorTileFetchResult.Tile)?.bytes

/** Whether [url]'s time is still to come; one that has passed is dropped. */
private fun ConcurrentHashMap<String, Long>.holds(url: String, nowMillis: Long): Boolean {
    val until = this[url] ?: return false
    return (nowMillis < until).also { if (!it) remove(url, until) }
}

private fun VectorTileSource.uses(archiveUrl: String): Boolean =
    archiveUrl == basemapUrl || archiveUrl == extras?.archiveUrl

/**
 * Answers OpenHikes Protomaps basemap and extras vector tiles, from the tiles browsed before
 * ([BrowsedVectorTiles]) and otherwise from the server, with concurrent in-flight request
 * coalescing, HTTP `410 Gone` manifest refresh + retry, and per-archive `Retry-After` failure
 * pauses so extras outages never stall basemap rendering.
 *
 * A tile is looked for on the device before the network policy is asked about anything, so ground
 * seen online stays drawn when the signal drops, and costs no request to look at again. When the
 * server cannot be asked or does not answer, a copy an older archive left is drawn instead.
 */
@Singleton
class VectorTileNetworkClient @Inject constructor(
    @TileOkHttpClient private val okHttpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val browsedTiles: BrowsedVectorTiles,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val admissionLock = Any()

    private class Download(val result: Deferred<FetchOutcome>, var readers: Int = 0)

    // A widget's live restriction must also govern a producer it joins. Coalesce only readers
    // with the same restriction, while sharing the same disk and memory caches with every map.
    private val inFlight = mutableMapOf<TileRequest, Download>()

    /** On the monotonic clock: a wall clock set back would leave an archive alone for hours. */
    private val pausedUntilByArchive = ConcurrentHashMap<String, Long>()

    /**
     * Tiles whose answer was too long, by URL, on the same clock. The live map asks again for a tile
     * it lacks every few minutes for as long as it is open, and each such answer is read up to
     * [MAX_TILE_BYTES] before it is given up. The URL names the archive, so a newer one is asked at once.
     */
    private val tooLongUntilByUrl = ConcurrentHashMap<String, Long>()

    suspend fun fetchBasemapTile(address: TileAddress, onDeviceOnly: () -> Boolean = { false }): VectorTileFetchResult =
        fetchTile(address = address, onDeviceOnly = onDeviceOnly, isExtras = false)

    suspend fun fetchExtrasTile(address: TileAddress, onDeviceOnly: () -> Boolean = { false }): VectorTileFetchResult =
        fetchTile(address = address, onDeviceOnly = onDeviceOnly, isExtras = true)

    /**
     * The basemap tile at [address] as last browsed, asking the server nothing: empty where the server had
     * none, `null` when it was not browsed.
     */
    suspend fun heldBasemapTile(address: TileAddress): ByteArray? = heldTile(address, isExtras = false).bytesOrNull()

    /** The extras tile at [address] as last browsed, as [heldBasemapTile] answers. */
    suspend fun heldExtrasTile(address: TileAddress): ByteArray? = heldTile(address, isExtras = true).bytesOrNull()

    /** How long the archive is still left alone after a failure; 0 when it may be asked. */
    fun pauseRemainingMillis(archiveUrl: String): Long =
        pausedUntilByArchive[archiveUrl]?.let { (it - clock.monotonicMillis()).coerceAtLeast(0L) } ?: 0L

    private suspend fun fetchTile(
        address: TileAddress,
        isExtras: Boolean,
        onDeviceOnly: () -> Boolean
    ): VectorTileFetchResult {
        if (!address.isValid) return VectorTileFetchResult.Missing
        val source = archivesManager.activeSource.value
        val result = when {
            source != null -> fetchOrRefreshOnRetired(source, address, isExtras, onDeviceOnly)
            tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed ->
                VectorTileFetchResult.Unavailable

            else -> VectorTileFetchResult.Offline
        }
        return when (result) {
            is VectorTileFetchResult.Tile, VectorTileFetchResult.Missing -> result
            VectorTileFetchResult.Offline, VectorTileFetchResult.Unavailable, VectorTileFetchResult.Refused,
            is VectorTileFetchResult.Paused -> heldTile(address, isExtras) ?: result
        }
    }

    /** The copy of a tile on this device, of the archive in use or else of an older one, or `null` without one. */
    private suspend fun heldTile(address: TileAddress, isExtras: Boolean): VectorTileFetchResult? {
        val request = archivesManager.activeSource.value?.requestFor(address, isExtras) ?: return null
        val inMemory = browsedTiles.inMemory(request.url)
        val stored = if (inMemory == null) {
            withContext(ioDispatcher) { browsedTiles.read(request.storedName) }
        } else {
            null
        }
        return when {
            inMemory != null -> outcomeOf(inMemory).toResult()
            stored == null -> null
            stored.archiveName == request.archiveName -> outcomeOf(stored.bytes).toResult()
            else -> VectorTileFetchResult.Tile(stored.bytes, isOutdated = true)
        }
    }

    private suspend fun fetchOrRefreshOnRetired(
        source: VectorTileSource,
        address: TileAddress,
        isExtras: Boolean,
        onDeviceOnly: () -> Boolean
    ): VectorTileFetchResult {
        val firstOutcome = fetchFromSource(source, address, isExtras, onDeviceOnly)
        return when {
            firstOutcome != FetchOutcome.Retired -> firstOutcome.toResult()
            onDeviceOnly() -> VectorTileFetchResult.Offline
            archivesManager.movedFrom(source) -> {
                val nextSource = archivesManager.activeSource.value
                nextSource?.let { fetchFromSource(it, address, isExtras, onDeviceOnly).toResult() }
                    ?: VectorTileFetchResult.Unavailable
            }

            archivesManager.lastReadFailed -> VectorTileFetchResult.Unavailable
            else -> VectorTileFetchResult.Refused
        }
    }

    private suspend fun fetchFromSource(
        source: VectorTileSource,
        address: TileAddress,
        isExtras: Boolean,
        onDeviceOnly: () -> Boolean
    ): FetchOutcome {
        val request = source.requestFor(address, isExtras, onDeviceOnly) ?: return FetchOutcome.Missing
        return fetchCoalesced(request)
    }

    // Lookup and admission share the lock. A reader can see either the producer or the result it
    // left in memory, with no gap between a miss and joining. No I/O runs under this lock.
    private suspend fun fetchCoalesced(request: TileRequest): FetchOutcome {
        val url = request.url
        val download = synchronized(admissionLock) {
            browsedTiles.inMemory(url)?.let { return outcomeOf(it) }
            inFlight.getOrPut(request) {
                Download(applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) { load(request) })
            }.also { it.readers++ }
        }
        return try {
            download.result.await()
        } finally {
            val abandoned = synchronized(admissionLock) {
                download.readers--
                if (download.readers == 0 || download.result.isCompleted) inFlight.remove(request, download)
                download.readers == 0
            }
            if (abandoned) download.result.cancel()
        }
    }

    /** From the disk when the archive in use left a copy there, else from the server, keeping what it answers. */
    private suspend fun load(request: TileRequest): FetchOutcome {
        val clears = browsedTiles.clears()
        val stored = browsedTiles.read(request.storedName)
        if (stored?.archiveName == request.archiveName) {
            browsedTiles.holdInMemory(request.url, stored, clears)
            return outcomeOf(stored.bytes)
        }
        val outcome = executeWithSingleConnectionRetry(request)
        val bytes = when (outcome) {
            is FetchOutcome.Tile -> outcome.bytes
            FetchOutcome.Missing -> EMPTY_TILE
            FetchOutcome.Retired, FetchOutcome.Unavailable, is FetchOutcome.Paused, FetchOutcome.Offline,
            FetchOutcome.Refused -> null
        }
        if (bytes != null) {
            val tile = BrowsedVectorTiles.StoredTile(request.archiveName, bytes, clock.nowEpochMillis())
            browsedTiles.holdInMemory(request.url, tile, clears)
            browsedTiles.write(request.storedName, tile, clears) {
                archivesManager.activeSource.value?.uses(request.archiveUrl) == true
            }
        }
        return outcome
    }

    private suspend fun executeWithSingleConnectionRetry(request: TileRequest): FetchOutcome =
        withContext(ioDispatcher) {
            val archiveUrl = request.archiveUrl
            var attempt = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                // Before the pause: a signal that is going often fails a request first, and the map
                // draws from further out only where it hears there is no connection.
                if (!tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed) {
                    return@withContext FetchOutcome.Offline
                }
                val pausedFor = pauseRemainingMillis(archiveUrl)
                if (pausedFor > 0L) return@withContext FetchOutcome.Paused(pausedFor)
                val wasTooLong = tooLongUntilByUrl.holds(request.url, clock.monotonicMillis())
                if (wasTooLong) return@withContext FetchOutcome.Refused
                try {
                    if (request.onDeviceOnly()) return@withContext FetchOutcome.Offline
                    return@withContext executeOnce(url = request.url, archiveUrl = archiveUrl)
                } catch (_: IOException) {
                    if (!tileNetworkPolicy.decide(TileNetworkPurpose.INTERACTIVE).isAllowed) {
                        return@withContext FetchOutcome.Offline
                    }
                    if (attempt >= 1) {
                        pauseArchive(archiveUrl, DEFAULT_FAILURE_PAUSE_MILLIS)
                        return@withContext FetchOutcome.Unavailable
                    }
                    attempt++
                }
            }
            @Suppress("UNREACHABLE_CODE")
            FetchOutcome.Unavailable
        }

    private suspend fun executeOnce(url: String, archiveUrl: String): FetchOutcome {
        val request = Request.Builder().url(url).get().build()
        return okHttpClient.executeCancellably(request) { response ->
            val code = response.code
            when {
                code == HttpURLConnection.HTTP_OK -> {
                    // Not an IOException, which would have the same tile asked for again at once.
                    response.body.boundedBytes(MAX_TILE_BYTES)?.let(::outcomeOf) ?: run {
                        tooLongUntilByUrl[url] = clock.monotonicMillis() + TOO_LONG_PAUSE_MILLIS
                        FetchOutcome.Refused
                    }
                }

                code == HttpURLConnection.HTTP_NO_CONTENT || code == HttpURLConnection.HTTP_NOT_FOUND ->
                    FetchOutcome.Missing

                code == HttpURLConnection.HTTP_GONE -> FetchOutcome.Retired

                code == RetryAfterParser.HTTP_TOO_MANY_REQUESTS || code in HTTP_SERVER_ERROR_RANGE -> {
                    val now = clock.nowEpochMillis()
                    val retryAfter = RetryAfterParser.parseDelayMillis(code, response.header("Retry-After"), now)
                    pauseArchive(archiveUrl, maxOf(DEFAULT_FAILURE_PAUSE_MILLIS, retryAfter ?: 0L))
                    FetchOutcome.Unavailable
                }

                else -> FetchOutcome.Refused
            }
        }
    }

    private fun pauseArchive(archiveUrl: String, delayMillis: Long) {
        val deadline = clock.monotonicMillis() + delayMillis
        pausedUntilByArchive.compute(archiveUrl) { _, existing ->
            if (existing == null || deadline > existing) deadline else existing
        }
    }

    private fun outcomeOf(bytes: ByteArray): FetchOutcome =
        if (bytes.isEmpty()) FetchOutcome.Missing else FetchOutcome.Tile(bytes)

    private sealed interface FetchOutcome {
        data class Tile(val bytes: ByteArray) : FetchOutcome
        data object Missing : FetchOutcome
        data object Retired : FetchOutcome
        data object Unavailable : FetchOutcome
        data class Paused(val remainingMillis: Long) : FetchOutcome
        data object Offline : FetchOutcome
        data object Refused : FetchOutcome

        fun toResult(): VectorTileFetchResult = when (this) {
            is Tile -> VectorTileFetchResult.Tile(bytes)
            Missing -> VectorTileFetchResult.Missing
            Retired, Unavailable -> VectorTileFetchResult.Unavailable
            is Paused -> VectorTileFetchResult.Paused(remainingMillis)
            Offline -> VectorTileFetchResult.Offline
            Refused -> VectorTileFetchResult.Refused
        }
    }

    companion object {
        const val DEFAULT_FAILURE_PAUSE_MILLIS = 60_000L

        /** A tile is at most a few MB unpacked, and this is also the most a map square may be. */
        const val MAX_TILE_BYTES = 16L * 1024 * 1024

        /** How long a tile whose answer was too long is not asked for again. */
        const val TOO_LONG_PAUSE_MILLIS = 6 * 3_600_000L
        private val EMPTY_TILE = ByteArray(0)
        private val HTTP_SERVER_ERROR_RANGE = 500..599
    }
}
