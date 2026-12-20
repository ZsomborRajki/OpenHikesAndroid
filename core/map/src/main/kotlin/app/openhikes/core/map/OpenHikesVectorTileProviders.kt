package app.openhikes.core.map

import app.openhikes.core.common.vectortile.MvtOverzoom
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TileNetworkPurpose
import app.openhikes.core.network.TileNetworkPolicy
import app.openhikes.core.network.VectorTileFetchResult
import app.openhikes.core.network.VectorTileNetworkClient
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.VectorTileProvider

private val EMPTY_TILE = ByteArray(0)

/**
 * Thrown by OpenHikes vector tile providers when a tile cannot currently be fetched due to
 * offline state or a transient upstream failure, preventing MapLibre from caching an empty tile
 * and letting MapLibre fall back to lower-zoom tiles until connectivity or upstream health recovers.
 */
class TileUnavailableException(message: String) : IOException(message)

/**
 * Resolves OpenHikes Protomaps basemap vector tiles offline-first from installed local country
 * `.pmtiles` archives, falling back to `tiles.openhikes.app` only when interactive network access
 * is permitted, and to the tiles [keptTiles] kept near a hike when the network cannot serve one.
 */
@Singleton
class OpenHikesBasemapTileProvider @Inject constructor(
    private val offlineArchives: OfflineTileArchiveSource,
    private val networkClient: VectorTileNetworkClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val keptTiles: KeptVectorTiles
) : VectorTileProvider {
    override suspend fun loadTile(tile: TileCoordinate): ByteArray = resolveVectorTile(
        tile = tile,
        readOffline = offlineArchives::readBasemapTile,
        fetchOnline = networkClient::fetchBasemapTile,
        tileNetworkPolicy = tileNetworkPolicy,
        kept = KeptSource(keptTiles, KeptTileSource.OPENHIKES_BASEMAP)
    )
}

/**
 * Resolves OpenHikes extras vector tiles (trails, paths, parks, cliffs, ridges, POIs) offline-first
 * from installed local country `.pmtiles` archives, falling back to `tiles.openhikes.app` when online
 * and to the tiles [keptTiles] kept near a hike when the network cannot serve one.
 */
@Singleton
class OpenHikesExtrasTileProvider @Inject constructor(
    private val offlineArchives: OfflineTileArchiveSource,
    private val networkClient: VectorTileNetworkClient,
    private val tileNetworkPolicy: TileNetworkPolicy,
    private val keptTiles: KeptVectorTiles
) : VectorTileProvider {
    override suspend fun loadTile(tile: TileCoordinate): ByteArray = resolveVectorTile(
        tile = tile,
        readOffline = offlineArchives::readExtrasTile,
        fetchOnline = networkClient::fetchExtrasTile,
        tileNetworkPolicy = tileNetworkPolicy,
        kept = KeptSource(keptTiles, KeptTileSource.OPENHIKES_EXTRAS)
    )
}

private class KeptSource(val tiles: KeptVectorTiles, val source: KeptTileSource)

/**
 * A downloaded country answers first, and what it holds is never kept: it is there offline already.
 * Otherwise the network answers while it may, and what it fetched is offered for keeping; when it
 * may not or fails, a tile kept near a hike answers before the tile counts as unavailable.
 *
 * With no connection, a tile neither a country nor the kept tiles hold is drawn from the nearest
 * ancestor one of them does hold, up to [MAX_OVERZOOM_LEVELS] zooms up, as MapLibre overzooms past
 * a source's deepest zoom ([MvtOverzoom]). With tiles kept the map asks for the OpenHikes server's
 * deepest zoom offline too, and this is what draws that zoom where only a shallower one is held: a
 * country downloaded without its extra detail, or ground kept only from further out.
 */
private suspend fun resolveVectorTile(
    tile: TileCoordinate,
    readOffline: (TileAddress) -> ByteArray?,
    fetchOnline: suspend (TileAddress) -> VectorTileFetchResult,
    tileNetworkPolicy: TileNetworkPolicy,
    kept: KeptSource
): ByteArray {
    val address = TileAddress(z = tile.zoomLevel, x = tile.x.toInt(), y = tile.y.toInt())
    val offline = if (address.isValid) readOffline(address) else null
    val keptKey = KeptTileKey(kept.source, address.z, address.x, address.y)
    return when {
        !address.isValid -> EMPTY_TILE
        offline != null -> offline
        !tileNetworkPolicy.awaitDecision(TileNetworkPurpose.INTERACTIVE).isAllowed ->
            heldWithNoConnection(address, readOffline, kept)

        else -> when (val fetched = fetchOnline(address)) {
            is VectorTileFetchResult.Tile -> fetched.bytes.also { kept.tiles.offer(keptKey, it) }
            VectorTileFetchResult.Missing -> EMPTY_TILE
            VectorTileFetchResult.Offline -> heldWithNoConnection(address, readOffline, kept)

            VectorTileFetchResult.Unavailable,
            VectorTileFetchResult.Refused -> kept.tiles.read(keptKey)
                ?: throw TileUnavailableException("Transient vector tile failure ($fetched) for $address")
        }
    }
}

/** With no connection: the kept tile, else one cut from a held ancestor, else unavailable. */
private suspend fun heldWithNoConnection(
    address: TileAddress,
    readOffline: (TileAddress) -> ByteArray?,
    kept: KeptSource
): ByteArray = kept.tiles.read(KeptTileKey(kept.source, address.z, address.x, address.y))
    ?: drawnFromAncestor(address, readOffline, kept)
    ?: throw TileUnavailableException("Offline and no local archive or kept tile contains $address")

/** [address] cut from the nearest ancestor a country or the kept tiles hold, or `null`. */
private suspend fun drawnFromAncestor(
    address: TileAddress,
    readOffline: (TileAddress) -> ByteArray?,
    kept: KeptSource
): ByteArray? {
    val shallowest = (address.z - MAX_OVERZOOM_LEVELS).coerceAtLeast(0)
    for (z in address.z - 1 downTo shallowest) {
        val ancestor = address.overzoomedTo(z)
        val bytes =
            readOffline(ancestor) ?: kept.tiles.read(KeptTileKey(kept.source, ancestor.z, ancestor.x, ancestor.y))
        if (bytes != null) {
            return try {
                MvtOverzoom.childOf(bytes, parent = ancestor, child = address)
            } catch (_: IllegalArgumentException) {
                // A tile that does not decode as MVT: nothing to draw from it.
                null
            } catch (_: IndexOutOfBoundsException) {
                null
            }
        }
    }
    return null
}

/** How many zooms up a tile held offline is still drawn from, as MapLibre would overzoom it. */
private const val MAX_OVERZOOM_LEVELS = 4
