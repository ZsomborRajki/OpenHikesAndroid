package app.openhikes.core.map

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.vectortile.OpenHikesLabelTileComposer
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TileAddress
import app.openhikes.core.ui.format.HikeMetricsFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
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
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) {
    fun create(
        basemapProvider: VectorTileProvider,
        extrasProvider: VectorTileProvider,
        extrasMinZoom: Int,
        extrasMaxZoom: Int,
        spec: OpenHikesLabelSpec
    ): OpenHikesLabelTileProvider = OpenHikesLabelTileProvider(
        basemapProvider = basemapProvider,
        extrasProvider = extrasProvider,
        extrasMinZoom = extrasMinZoom,
        extrasMaxZoom = extrasMaxZoom,
        spec = spec,
        defaultDispatcher = defaultDispatcher
    )
}

/**
 * In-process [VectorTileProvider] backing the OpenHikes map's names: each tile is the basemap tile's
 * places, water and landmarks, and the extras tile's huts and protected areas' names along their
 * edges, written by [OpenHikesLabelTileComposer] off the render thread.
 *
 * The extras only add huts the basemap files under another kind and the protected areas' names,
 * so a tile whose extras cannot be read is still named from the basemap; a basemap tile that
 * cannot be read fails as the basemap does, and MapLibre asks again.
 */
internal class OpenHikesLabelTileProvider(
    private val basemapProvider: VectorTileProvider,
    private val extrasProvider: VectorTileProvider,
    private val extrasMinZoom: Int,
    private val extrasMaxZoom: Int,
    private val spec: OpenHikesLabelSpec,
    private val defaultDispatcher: CoroutineDispatcher
) : VectorTileProvider {
    override suspend fun loadTile(tile: TileCoordinate): ByteArray = coroutineScope {
        val extrasCoord = extrasTileFor(tile)
        val extrasDeferred = extrasCoord?.let { coord -> async { loadExtras(coord) } }
        val basemapBytes = basemapProvider.loadTile(tile)
        val extrasBytes = extrasDeferred?.await()
        val projected = extrasCoord != null && extrasCoord != tile
        withContext(defaultDispatcher) {
            OpenHikesLabelTileComposer.compose(
                basemapBytes = basemapBytes,
                extrasBytes = extrasBytes,
                language = spec.language,
                heightText = { meters -> HikeMetricsFormatter.formatElevation(meters, spec.distanceUnit, spec.locale) },
                extrasTile = extrasCoord?.takeIf { projected }?.toTileAddress(),
                targetTile = tile.takeIf { projected }?.toTileAddress(),
                tile = tile.toTileAddress()
            )
        }
    }

    private suspend fun loadExtras(tile: TileCoordinate): ByteArray? {
        val attempt = runCatching { extrasProvider.loadTile(tile) }
        val failure = attempt.exceptionOrNull()
        if (failure is CancellationException) throw failure
        return attempt.getOrNull()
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
