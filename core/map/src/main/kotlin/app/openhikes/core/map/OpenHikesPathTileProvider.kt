package app.openhikes.core.map

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.vectortile.OpenHikesPathTileComposer
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

@Singleton
internal class OpenHikesPathTileProviderFactory @Inject constructor(
    private val tileNetworkPolicy: TileNetworkPolicy,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    fun create(
        basemapProvider: VectorTileProvider,
        extrasProvider: VectorTileProvider,
        extrasMaxZoom: Int,
        nowMs: () -> Long = System::currentTimeMillis
    ): OpenHikesPathTileProvider = OpenHikesPathTileProvider(
        basemapProvider = basemapProvider,
        extrasProvider = extrasProvider,
        extrasMaxZoom = extrasMaxZoom,
        tileNetworkPolicy = tileNetworkPolicy,
        defaultDispatcher = defaultDispatcher,
        nowMs = nowMs
    )
}

/**
 * In-process [VectorTileProvider] backing the OpenHikes map's composed `paths` source
 * ([OpenHikesPathTileComposer]): each tile's paths come from its extras tile, and from the basemap
 * only where the extras could not be read, so a path is never painted twice and a hiker offline
 * without extras still sees the basemap's paths. The basemap tile is read only when it is needed.
 *
 * A tile drawn from the basemap because its extras failed is asked for again once they can be
 * read ([ExtrasTileRetryTracker]), so the richer extras replace it.
 */
internal class OpenHikesPathTileProvider(
    private val basemapProvider: VectorTileProvider,
    private val extrasProvider: VectorTileProvider,
    private val extrasMaxZoom: Int,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val defaultDispatcher: CoroutineDispatcher,
    nowMs: () -> Long
) : VectorTileProvider {
    private val retryTracker = ExtrasTileRetryTracker(nowMs = nowMs)

    override suspend fun loadTile(tile: TileCoordinate): ByteArray {
        val extrasCoord = extrasTileFor(tile)
        val extrasBytes = loadExtras(tile, extrasCoord)
        val projected = extrasCoord != tile
        val fromExtras = extrasBytes?.let { bytes ->
            withContext(defaultDispatcher) {
                OpenHikesPathTileComposer.composeFromExtras(
                    extrasBytes = bytes,
                    extrasTile = extrasCoord.takeIf { projected }?.toTileAddress(),
                    targetTile = tile.takeIf { projected }?.toTileAddress()
                )
            }
        }
        if (fromExtras != null) return fromExtras
        val basemapBytes = basemapProvider.loadTile(tile)
        return withContext(defaultDispatcher) { OpenHikesPathTileComposer.composeFromBasemap(basemapBytes) }
    }

    suspend fun collectInvalidations(
        isTileVisible: (TileCoordinate) -> Boolean,
        onInvalidate: (TileCoordinate) -> Unit
    ) {
        coroutineScope {
            launch {
                tileNetworkPolicy.allowsInteractiveRequests
                    .filter { it }
                    .collect { retryTracker.popPendingTiles(isTileVisible).forEach(onInvalidate) }
            }
            while (true) {
                delay(RETRY_POLL_INTERVAL_MS)
                retryTracker.popDueRetries(isTileVisible).forEach(onInvalidate)
            }
        }
    }

    private suspend fun loadExtras(tile: TileCoordinate, extrasCoord: TileCoordinate): ByteArray? {
        val attempt = runCatching { extrasProvider.loadTile(extrasCoord) }
        val failure = attempt.exceptionOrNull()
        if (failure is CancellationException) throw failure
        if (failure != null) {
            retryTracker.markPending(
                tile,
                isOnline = tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed
            )
        } else {
            retryTracker.clear(tile)
        }
        return attempt.getOrNull()
    }

    private fun extrasTileFor(tile: TileCoordinate): TileCoordinate = if (tile.zoomLevel <= extrasMaxZoom) {
        tile
    } else {
        val shift = (tile.zoomLevel - extrasMaxZoom).coerceAtMost(MAX_PARENT_SHIFT)
        TileCoordinate(zoomLevel = extrasMaxZoom, x = tile.x shr shift, y = tile.y shr shift)
    }

    private fun TileCoordinate.toTileAddress(): TileAddress = TileAddress(z = zoomLevel, x = x.toInt(), y = y.toInt())

    private companion object {
        const val MAX_PARENT_SHIFT = 22
        const val RETRY_POLL_INTERVAL_MS = 5_000L
    }
}
