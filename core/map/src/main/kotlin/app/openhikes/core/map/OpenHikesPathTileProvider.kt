package app.openhikes.core.map

import android.os.SystemClock
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.vectortile.OpenHikesPathTileComposer
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.TileNetworkPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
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
        nowMs: () -> Long = SystemClock::elapsedRealtime
    ): OpenHikesPathTileProvider = OpenHikesPathTileProvider(
        basemapProvider = basemapProvider,
        extrasProvider = extrasProvider,
        extrasMaxZoom = extrasMaxZoom,
        extrasRetries = ExtrasTileRetryTracker(tileNetworkPolicy, nowMs),
        defaultDispatcher = defaultDispatcher
    )
}

/**
 * In-process [VectorTileProvider] backing the OpenHikes map's composed `paths` source
 * ([OpenHikesPathTileComposer]): each tile's paths come from its extras tile, and from the basemap
 * only where the extras could not be read, so a path is never painted twice and a hiker offline
 * without extras still sees the basemap's paths. The basemap tile is read only when it is needed.
 *
 * A tile drawn from the basemap because its extras failed is asked for again once they can be
 * read ([extrasRetries]), so the richer extras replace it.
 */
internal class OpenHikesPathTileProvider(
    private val basemapProvider: VectorTileProvider,
    private val extrasProvider: VectorTileProvider,
    private val extrasMaxZoom: Int,
    val extrasRetries: ExtrasTileRetryTracker,
    private val defaultDispatcher: CoroutineDispatcher
) : VectorTileProvider {
    override suspend fun loadTile(tile: TileCoordinate): ByteArray {
        val extrasCoord = extrasTileFor(tile)
        val extras = extrasProvider.loadExtras(extrasCoord)
        val projected = extrasCoord != tile
        val fromExtras = extras.getOrNull()?.let { bytes ->
            withContext(defaultDispatcher) {
                OpenHikesPathTileComposer.composeFromExtras(
                    extrasBytes = bytes,
                    extrasTile = extrasCoord.takeIf { projected }?.toTileAddress(),
                    targetTile = tile.takeIf { projected }?.toTileAddress()
                )
            }
        }
        if (fromExtras != null) {
            extrasRetries.record(tile, extras)
            return fromExtras
        }
        val basemapBytes = basemapProvider.loadTile(tile)
        extrasRetries.record(tile, extras)
        return withContext(defaultDispatcher) { OpenHikesPathTileComposer.composeFromBasemap(basemapBytes) }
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
    }
}
