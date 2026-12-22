package app.openhikes.core.map

import android.os.SystemClock
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.vectortile.OpenHikesWaterTileComposer
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
        extrasMaxZoom: Int,
        nowMs: () -> Long = SystemClock::elapsedRealtime
    ): OpenHikesWaterTileProvider = OpenHikesWaterTileProvider(
        basemapProvider = basemapProvider,
        extrasProvider = extrasProvider,
        extrasMinZoom = extrasMinZoom,
        extrasMaxZoom = extrasMaxZoom,
        extrasRetries = ExtrasTileRetryTracker(tileNetworkPolicy, nowMs),
        defaultDispatcher = defaultDispatcher
    )
}

/**
 * In-process [VectorTileProvider] backing OpenHikes's composed `water` vector source.
 *
 * Fetches raw basemap `water` geometries from [basemapProvider] and overlays OpenHikes `extras`
 * (`intermittent` and `culverts`) via [OpenHikesWaterTileComposer]. If [extrasProvider] is missing,
 * offline, empty, or fails transiently, base water continues to render cleanly and failed tiles are
 * tracked in [extrasRetries] for automatic invalidation once `extras` recovers or connectivity returns.
 */
internal class OpenHikesWaterTileProvider(
    private val basemapProvider: VectorTileProvider,
    private val extrasProvider: VectorTileProvider,
    private val extrasMinZoom: Int,
    private val extrasMaxZoom: Int,
    val extrasRetries: ExtrasTileRetryTracker,
    private val defaultDispatcher: CoroutineDispatcher
) : VectorTileProvider {
    override suspend fun loadTile(tile: TileCoordinate): ByteArray = coroutineScope {
        val basemapDeferred = async { basemapProvider.loadTile(tile) }
        val extrasCoord = extrasTileFor(tile)
        val extrasDeferred = extrasCoord?.let { coord -> async { extrasProvider.loadExtras(coord) } }

        val basemapBytes = basemapDeferred.await()
        val extras = extrasDeferred?.await()
        extrasRetries.record(tile, extras)

        val needsProjection = extrasCoord != null && extrasCoord != tile
        withContext(defaultDispatcher) {
            OpenHikesWaterTileComposer.compose(
                tileZoom = tile.zoomLevel,
                basemapBytes = basemapBytes,
                extrasBytes = extras?.getOrNull(),
                extrasTile = extrasCoord?.takeIf { needsProjection }?.toTileAddress(),
                targetTile = tile.takeIf { needsProjection }?.toTileAddress()
            )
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

    private companion object {
        const val MAX_PARENT_SHIFT = 22
    }
}
