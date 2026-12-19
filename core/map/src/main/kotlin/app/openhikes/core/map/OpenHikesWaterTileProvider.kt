package app.openhikes.core.map

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.vectortile.OpenHikesWaterTileComposer
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

/**
 * Factory creating tile-zoom-aware [OpenHikesWaterTileProvider] instances with injected
 * [TileNetworkPolicy] and `@DefaultDispatcher`.
 */
@Singleton
internal class OpenHikesWaterTileProviderFactory @Inject constructor(
    private val tileNetworkPolicy: TileNetworkPolicy,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    fun create(
        basemapProvider: VectorTileProvider,
        extrasProvider: VectorTileProvider,
        extrasMinZoom: Int,
        extrasMaxZoom: Int
    ): OpenHikesWaterTileProvider = OpenHikesWaterTileProvider(
        basemapProvider = basemapProvider,
        extrasProvider = extrasProvider,
        extrasMinZoom = extrasMinZoom,
        extrasMaxZoom = extrasMaxZoom,
        tileNetworkPolicy = tileNetworkPolicy,
        defaultDispatcher = defaultDispatcher
    )
}

/**
 * In-process [VectorTileProvider] backing OpenHikes's composed `water` vector source.
 *
 * Fetches raw basemap `water` geometries from [basemapProvider] and overlays OpenHikes `extras`
 * (`intermittent` and `culverts`) via [OpenHikesWaterTileComposer]. If [extrasProvider] is missing,
 * offline, empty, or fails transiently, base water continues to render cleanly and failed tiles are
 * tracked in [retryTracker] for automatic invalidation once `extras` recovers or connectivity returns.
 */
internal class OpenHikesWaterTileProvider(
    private val basemapProvider: VectorTileProvider,
    private val extrasProvider: VectorTileProvider,
    private val extrasMinZoom: Int,
    private val extrasMaxZoom: Int,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val defaultDispatcher: CoroutineDispatcher,
    nowMs: () -> Long = System::currentTimeMillis
) : VectorTileProvider {
    private val retryTracker = ExtrasTileRetryTracker(nowMs = nowMs)

    override suspend fun loadTile(tile: TileCoordinate): ByteArray = coroutineScope {
        val basemapDeferred = async { basemapProvider.loadTile(tile) }
        val extrasDeferred = if (tile.zoomLevel >= extrasMinZoom) {
            async { loadExtras(tile) }
        } else {
            null
        }

        val basemapBytes = basemapDeferred.await()
        val extrasOutcome = extrasDeferred?.await()
        recordOutcome(tile, extrasOutcome)

        val extrasBytes = (extrasOutcome as? ExtrasOutcome.Ready)?.bytes
        val extrasCoord = extrasTileFor(tile)
        val needsProjection = extrasCoord != null && extrasCoord != tile
        withContext(defaultDispatcher) {
            OpenHikesWaterTileComposer.compose(
                tileZoom = tile.zoomLevel,
                basemapBytes = basemapBytes,
                extrasBytes = extrasBytes,
                extrasTile = extrasCoord?.takeIf { needsProjection }?.toTileAddress(),
                targetTile = tile.takeIf { needsProjection }?.toTileAddress()
            )
        }
    }

    suspend fun collectInvalidations(
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        coroutineScope {
            launch {
                tileNetworkPolicy.allowsInteractiveRequests
                    .filter { it }
                    .collect { invalidateOnNetworkAvailable(isTileVisible, onInvalidate) }
            }
            while (true) {
                delay(RETRY_POLL_INTERVAL_MS)
                invalidateDueRetries(isTileVisible, onInvalidate)
            }
        }
    }

    fun invalidateDueRetries(isTileVisible: (TileCoordinate) -> Boolean, onInvalidate: (TileCoordinate) -> Unit) {
        retryTracker.popDueRetries(isTileVisible).forEach(onInvalidate)
    }

    fun invalidateOnNetworkAvailable(
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        retryTracker.popPendingTiles(isTileVisible).forEach(onInvalidate)
    }

    private suspend fun loadExtras(tile: TileCoordinate): ExtrasOutcome {
        val extrasCoord = extrasTileFor(tile) ?: return ExtrasOutcome.NotNeeded
        val attempt = runCatching { extrasProvider.loadTile(extrasCoord) }
        val failure = attempt.exceptionOrNull()
        return when {
            failure is CancellationException -> throw failure
            failure != null -> {
                val online = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed
                ExtrasOutcome.Unavailable(isOnline = online)
            }
            else -> ExtrasOutcome.Ready(attempt.getOrThrow())
        }
    }

    private fun recordOutcome(tile: TileCoordinate, outcome: ExtrasOutcome?) {
        when (outcome) {
            null, ExtrasOutcome.NotNeeded, is ExtrasOutcome.Ready -> retryTracker.clear(tile)
            is ExtrasOutcome.Unavailable -> retryTracker.markPending(tile, isOnline = outcome.isOnline)
        }
    }

    private fun extrasTileFor(tile: TileCoordinate): TileCoordinate? = when {
        tile.zoomLevel < extrasMinZoom -> null
        tile.zoomLevel <= extrasMaxZoom -> tile
        else -> {
            val shift = (tile.zoomLevel - extrasMaxZoom).coerceAtMost(MAX_PARENT_SHIFT)
            TileCoordinate(
                zoomLevel = extrasMaxZoom,
                x = tile.x shr shift,
                y = tile.y shr shift
            )
        }
    }

    private fun TileCoordinate.toTileAddress(): TileAddress = TileAddress(z = zoomLevel, x = x.toInt(), y = y.toInt())

    private sealed interface ExtrasOutcome {
        data object NotNeeded : ExtrasOutcome
        data class Ready(val bytes: ByteArray) : ExtrasOutcome
        data class Unavailable(val isOnline: Boolean) : ExtrasOutcome
    }

    companion object {
        private const val MAX_PARENT_SHIFT = 22
        private const val RETRY_POLL_INTERVAL_MS = 5_000L
    }
}

/**
 * The composed tiles drawn without their extras because the extras could not be read, and when
 * to ask for each again: in [RETRY_INTERVAL_MS] while online, and once the network returns while
 * offline. Shared by the composed water and path sources.
 */
internal class ExtrasTileRetryTracker(private val nowMs: () -> Long) {
    private val lock = Any()
    private val pending: MutableMap<TileCoordinate, Long> =
        object : LinkedHashMap<TileCoordinate, Long>(CAPACITY, LOAD_FACTOR, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileCoordinate, Long>?): Boolean =
                size > MAX_PENDING_TILES
        }

    fun clear(tile: TileCoordinate) {
        synchronized(lock) { pending.remove(tile) }
    }

    fun markPending(tile: TileCoordinate, isOnline: Boolean) {
        synchronized(lock) {
            pending[tile] = if (isOnline) nowMs() + RETRY_INTERVAL_MS else Long.MAX_VALUE
        }
    }

    fun popDueRetries(isTileVisible: (TileCoordinate) -> Boolean): List<TileCoordinate> = synchronized(lock) {
        val currentMs = nowMs()
        val due = ArrayList<TileCoordinate>()
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val (tile, retryAtMs) = iterator.next()
            if (retryAtMs <= currentMs) {
                iterator.remove()
                if (isTileVisible(tile)) due.add(tile)
            }
        }
        due
    }

    fun popPendingTiles(isTileVisible: (TileCoordinate) -> Boolean): List<TileCoordinate> = synchronized(lock) {
        val all = ArrayList<TileCoordinate>(pending.size)
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val (tile, _) = iterator.next()
            iterator.remove()
            if (isTileVisible(tile)) all.add(tile)
        }
        all
    }

    companion object {
        const val RETRY_INTERVAL_MS = 61_000L
        private const val MAX_PENDING_TILES = 256
        private const val CAPACITY = 64
        private const val LOAD_FACTOR = 0.75f
    }
}
