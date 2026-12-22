package app.openhikes.core.map

import android.os.SystemClock
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.vectortile.OpenHikesLabelTileComposer
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

/**
 * What the map's names are written in: the app's map language ([app.openhikes.core.model.MapNameLanguage]),
 * the hiker's units, and the locale their heights' digits are grouped in. A change to any of them
 * gives the map a new label source, so names already drawn are written again.
 */
internal data class OpenHikesLabelSpec(val language: String, val distanceUnit: DistanceUnit, val locale: Locale)

@Singleton
internal class OpenHikesLabelTileProviderFactory @Inject constructor(
    private val tileNetworkPolicy: TileNetworkPolicy,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    fun create(
        basemapProvider: VectorTileProvider,
        extrasProvider: VectorTileProvider,
        extrasMinZoom: Int,
        extrasMaxZoom: Int,
        spec: OpenHikesLabelSpec,
        nowMs: () -> Long = SystemClock::elapsedRealtime
    ): OpenHikesLabelTileProvider = OpenHikesLabelTileProvider(
        basemapProvider = basemapProvider,
        extrasProvider = extrasProvider,
        extrasMinZoom = extrasMinZoom,
        extrasMaxZoom = extrasMaxZoom,
        spec = spec,
        extrasRetries = ExtrasTileRetryTracker(tileNetworkPolicy, nowMs),
        defaultDispatcher = defaultDispatcher
    )
}

/**
 * In-process [VectorTileProvider] backing the OpenHikes map's names: each tile is the basemap tile's
 * places, water and landmarks, and the extras tile's huts and protected areas' names along their
 * edges, written by [OpenHikesLabelTileComposer] off the render thread.
 *
 * The same source carries Carto point symbols, including unnamed ones. Missing extras leave
 * the basemap's own points and names intact, and the tile is asked for again once they can be read
 * ([extrasRetries]). An unreadable basemap fails the request, which MapLibre does not repeat for a
 * tile in view: the live map's sources ask again ([LiveMapTileRetries]).
 */
internal class OpenHikesLabelTileProvider(
    private val basemapProvider: VectorTileProvider,
    private val extrasProvider: VectorTileProvider,
    private val extrasMinZoom: Int,
    private val extrasMaxZoom: Int,
    private val spec: OpenHikesLabelSpec,
    val extrasRetries: ExtrasTileRetryTracker,
    private val defaultDispatcher: CoroutineDispatcher
) : VectorTileProvider {
    override suspend fun loadTile(tile: TileCoordinate): ByteArray = coroutineScope {
        val extrasCoord = extrasTileFor(tile)
        val extrasDeferred = extrasCoord?.let { coord -> async { extrasProvider.loadExtras(coord) } }
        val basemapBytes = basemapProvider.loadTile(tile)
        val extras = extrasDeferred?.await()
        extrasRetries.record(tile, extras)
        val projected = extrasCoord != null && extrasCoord != tile
        withContext(defaultDispatcher) {
            OpenHikesLabelTileComposer.compose(
                basemapBytes = basemapBytes,
                extrasBytes = extras?.getOrNull(),
                language = spec.language,
                heightText = { meters -> HikeMetricsFormatter.formatElevation(meters, spec.distanceUnit, spec.locale) },
                extrasTile = extrasCoord?.takeIf { projected }?.toTileAddress(),
                targetTile = tile.takeIf { projected }?.toTileAddress(),
                tile = tile.toTileAddress()
            )
        }
    }

    private fun extrasTileFor(tile: TileCoordinate): TileCoordinate? = when {
        tile.zoomLevel < extrasMinZoom -> null
        tile.zoomLevel <= extrasMaxZoom -> tile
        else -> {
            val shift = (tile.zoomLevel - extrasMaxZoom).coerceAtMost(MAX_PARENT_SHIFT)
            TileCoordinate(zoomLevel = extrasMaxZoom, x = tile.x shr shift, y = tile.y shr shift)
        }
    }

    private fun TileCoordinate.toTileAddress(): TileAddress = TileAddress(z = zoomLevel, x = x.toInt(), y = y.toInt())

    private companion object {
        const val MAX_PARENT_SHIFT = 22
    }
}
