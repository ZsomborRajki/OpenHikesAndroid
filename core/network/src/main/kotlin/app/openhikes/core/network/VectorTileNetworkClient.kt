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
    data class Tile(val bytes: ByteArray) : VectorTileFetchResult {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Tile && bytes.contentEquals(other.bytes))

        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data object Missing : VectorTileFetchResult
    data object Unavailable : VectorTileFetchResult
    data object Offline : VectorTileFetchResult
    data object Refused : VectorTileFetchResult
}

/**
 * Fetches online OpenHikes Protomaps basemap and extras vector tiles with in-memory LRU caching,
 * concurrent in-flight request coalescing, HTTP `410 Gone` manifest refresh + retry, and
 * per-archive `Retry-After` failure pauses so extras outages never stall basemap rendering.
 */
@Singleton
class VectorTileNetworkClient @Inject constructor(
    @TileOkHttpClient private val okHttpClient: OkHttpClient,
    private val archivesManager: VectorTileArchivesManager,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val cacheLock = Any()
    private val tileCache = object : LinkedHashMap<String, CachedTileEntry>(CACHE_CAPACITY, CACHE_LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedTileEntry>?): Boolean =
            size > CACHE_CAPACITY
    }
    private class Download(val result: Deferred<FetchOutcome>, var readers: Int = 0)

    private val inFlight = mutableMapOf<String, Download>()
    private val pausedUntilByArchive = ConcurrentHashMap<String, Long>()

    suspend fun fetchBasemapTile(address: TileAddress): VectorTileFetchResult =
        fetchTile(address = address, isExtras = false)

    suspend fun fetchExtrasTile(address: TileAddress): VectorTileFetchResult =
        fetchTile(address = address, isExtras = true)

    fun forgetTile(url: String) {
        synchronized(cacheLock) {
            tileCache.remove(url)
        }
    }

    fun isArchivePaused(archiveUrl: String): Boolean {
        val until = pausedUntilByArchive[archiveUrl] ?: return false
        return clock.nowEpochMillis() < until
    }

    private suspend fun fetchTile(address: TileAddress, isExtras: Boolean): VectorTileFetchResult {
        val source = archivesManager.activeSource.value
        return when {
            !address.isValid -> VectorTileFetchResult.Missing
            !tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed -> VectorTileFetchResult.Offline
            source == null -> VectorTileFetchResult.Unavailable
            else -> fetchOrRefreshOnRetired(source, address, isExtras)
        }
    }

    private suspend fun fetchOrRefreshOnRetired(
        source: VectorTileSource,
        address: TileAddress,
        isExtras: Boolean
    ): VectorTileFetchResult {
        val firstOutcome = fetchFromSource(source, address, isExtras)
        return when {
            firstOutcome != FetchOutcome.Retired -> firstOutcome.toResult()
            archivesManager.movedFrom(source) -> {
                val nextSource = archivesManager.activeSource.value
                nextSource?.let { fetchFromSource(it, address, isExtras).toResult() }
                    ?: VectorTileFetchResult.Unavailable
            }

            archivesManager.lastReadFailed -> VectorTileFetchResult.Unavailable
            else -> VectorTileFetchResult.Refused
        }
    }

    private suspend fun fetchFromSource(
        source: VectorTileSource,
        address: TileAddress,
        isExtras: Boolean
    ): FetchOutcome {
        val archiveUrl = if (isExtras) source.extras?.archiveUrl else source.basemapUrl
        val url = if (isExtras) source.extrasTileUrl(address) else source.basemapTileUrl(address)
        if (archiveUrl == null || url == null) return FetchOutcome.Missing
        return fetchCoalesced(url, archiveUrl)
    }

    // Lookup and admission share the cache lock. A reader can see either the producer or its
    // cached result, with no gap between a miss and joining. No I/O runs under this lock.
    private suspend fun fetchCoalesced(url: String, archiveUrl: String): FetchOutcome {
        val download = synchronized(cacheLock) {
            tileCache[url]?.let { cached ->
                return when (cached) {
                    is CachedTileEntry.Data -> FetchOutcome.Tile(cached.bytes)
                    CachedTileEntry.Missing -> FetchOutcome.Missing
                }
            }
            inFlight.getOrPut(url) {
                Download(
                    applicationScope.async(ioDispatcher, start = CoroutineStart.LAZY) {
                        executeWithSingleConnectionRetry(url, archiveUrl).also { cacheIfApplicable(url, it) }
                    }
                )
            }.also { it.readers++ }
        }
        return try {
            download.result.await()
        } finally {
            val abandoned = synchronized(cacheLock) {
                download.readers--
                if (download.readers == 0 || download.result.isCompleted) inFlight.remove(url, download)
                download.readers == 0
            }
            if (abandoned) download.result.cancel()
        }
    }

    private suspend fun executeWithSingleConnectionRetry(url: String, archiveUrl: String): FetchOutcome =
        withContext(ioDispatcher) {
            var attempt = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (isArchivePaused(archiveUrl)) return@withContext FetchOutcome.Unavailable
                if (!tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed) {
                    return@withContext FetchOutcome.Offline
                }
                try {
                    return@withContext executeOnce(url = url, archiveUrl = archiveUrl)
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
                    val bytes = response.body.bytes()
                    if (bytes.isEmpty()) FetchOutcome.Missing else FetchOutcome.Tile(bytes)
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
        val deadline = clock.nowEpochMillis() + delayMillis
        pausedUntilByArchive.compute(archiveUrl) { _, existing ->
            if (existing == null || deadline > existing) deadline else existing
        }
    }

    private fun cacheIfApplicable(url: String, outcome: FetchOutcome) {
        val entry = when (outcome) {
            is FetchOutcome.Tile -> CachedTileEntry.Data(outcome.bytes)
            FetchOutcome.Missing -> CachedTileEntry.Missing
            else -> return
        }
        synchronized(cacheLock) {
            tileCache[url] = entry
        }
    }

    private sealed interface CachedTileEntry {
        data class Data(val bytes: ByteArray) : CachedTileEntry
        data object Missing : CachedTileEntry
    }

    private sealed interface FetchOutcome {
        data class Tile(val bytes: ByteArray) : FetchOutcome
        data object Missing : FetchOutcome
        data object Retired : FetchOutcome
        data object Unavailable : FetchOutcome
        data object Offline : FetchOutcome
        data object Refused : FetchOutcome

        fun toResult(): VectorTileFetchResult = when (this) {
            is Tile -> VectorTileFetchResult.Tile(bytes)
            Missing -> VectorTileFetchResult.Missing
            Retired, Unavailable -> VectorTileFetchResult.Unavailable
            Offline -> VectorTileFetchResult.Offline
            Refused -> VectorTileFetchResult.Refused
        }
    }

    companion object {
        const val CACHE_CAPACITY = 128
        const val DEFAULT_FAILURE_PAUSE_MILLIS = 60_000L
        private const val CACHE_LOAD_FACTOR = 0.75f
        private val HTTP_SERVER_ERROR_RANGE = 500..599
    }
}
