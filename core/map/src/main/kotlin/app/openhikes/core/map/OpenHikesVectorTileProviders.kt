package app.openhikes.core.map

import app.openhikes.core.common.vectortile.MvtOverzoom
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.TileAddress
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
 * `.pmtiles` archives, then from the tiles browsed before or `tiles.openhikes.app`
 * ([VectorTileNetworkClient]), and from the tiles [keptTiles] kept near a hike when neither has one.
 */
@Singleton
class OpenHikesBasemapTileProvider @Inject constructor(
    offlineArchives: OfflineTileArchiveSource,
    networkClient: VectorTileNetworkClient,
    keptTiles: KeptVectorTiles,
    missingTiles: MissingMapTiles
) : VectorTileProvider {
    private val resolver = VectorTileResolver(
        source = KeptTileSource.OPENHIKES_BASEMAP,
        readCountry = offlineArchives::readBasemapTile,
        fetch = networkClient::fetchBasemapTile,
        readBrowsed = networkClient::heldBasemapTile,
        keptTiles = keptTiles,
        missingTiles = missingTiles
    )

    override suspend fun loadTile(tile: TileCoordinate): ByteArray = resolver.resolve(tile)
}

/**
 * Resolves OpenHikes extras vector tiles (trails, paths, parks, cliffs, ridges, POIs) offline-first
 * from installed local country `.pmtiles` archives, then from the tiles browsed before or
 * `tiles.openhikes.app`, and from the tiles [keptTiles] kept near a hike when neither has one.
 */
@Singleton
class OpenHikesExtrasTileProvider @Inject constructor(
    offlineArchives: OfflineTileArchiveSource,
    networkClient: VectorTileNetworkClient,
    keptTiles: KeptVectorTiles,
    missingTiles: MissingMapTiles
) : VectorTileProvider {
    private val resolver = VectorTileResolver(
        source = KeptTileSource.OPENHIKES_EXTRAS,
        readCountry = offlineArchives::readExtrasTile,
        fetch = networkClient::fetchExtrasTile,
        readBrowsed = networkClient::heldExtrasTile,
        keptTiles = keptTiles,
        missingTiles = missingTiles
    )

    override suspend fun loadTile(tile: TileCoordinate): ByteArray = resolver.resolve(tile)
}

/**
 * A downloaded country answers first, and what it holds is never kept: it is there offline already.
 * Otherwise a tile browsed before or the network answers, and that tile is offered for keeping;
 * when neither can, a tile kept near a hike answers before the tile counts as unavailable.
 *
 * With no connection, a tile that nothing on the device holds is drawn from the nearest ancestor
 * something does hold, up to [MAX_OVERZOOM_LEVELS] zooms up, as MapLibre overzooms past a source's
 * deepest zoom ([MvtOverzoom]). The map asks for the OpenHikes server's deepest zoom offline too,
 * so its sources stay the same ones when the signal drops, and this is what draws that zoom where
 * only a shallower one is held: a country downloaded without its extra detail, or ground looked at
 * or kept only from further out.
 *
 * A tile that is unavailable, or drawn from an ancestor, is noted in [missingTiles], so the map
 * asks for it again once there is a connection.
 */
private class VectorTileResolver(
    private val source: KeptTileSource,
    private val readCountry: (TileAddress) -> ByteArray?,
    private val fetch: suspend (TileAddress) -> VectorTileFetchResult,
    private val readBrowsed: suspend (TileAddress) -> ByteArray?,
    private val keptTiles: KeptVectorTiles,
    private val missingTiles: MissingMapTiles
) {
    suspend fun resolve(tile: TileCoordinate): ByteArray {
        val address = TileAddress(z = tile.zoomLevel, x = tile.x.toInt(), y = tile.y.toInt())
        if (!address.isValid) return EMPTY_TILE
        return readCountry(address) ?: when (val fetched = fetch(address)) {
            is VectorTileFetchResult.Tile -> fetched.bytes.also { keptTiles.offer(keptKey(address), it) }
            VectorTileFetchResult.Missing -> EMPTY_TILE
            VectorTileFetchResult.Offline -> keptTiles.read(keptKey(address)) ?: run {
                missingTiles.note()
                drawnFromAncestor(address)
                    ?: throw TileUnavailableException("Offline and nothing on this device holds $address")
            }

            VectorTileFetchResult.Unavailable, VectorTileFetchResult.Refused ->
                keptTiles.read(keptKey(address)) ?: run {
                    missingTiles.note()
                    throw TileUnavailableException("Transient vector tile failure ($fetched) for $address")
                }
        }
    }

    /** [address] cut from the nearest ancestor a country, the tiles kept or those browsed hold, or `null`. */
    private suspend fun drawnFromAncestor(address: TileAddress): ByteArray? {
        val shallowest = (address.z - MAX_OVERZOOM_LEVELS).coerceAtLeast(0)
        for (z in address.z - 1 downTo shallowest) {
            val ancestor = address.overzoomedTo(z)
            val bytes = readCountry(ancestor) ?: keptTiles.read(keptKey(ancestor)) ?: readBrowsed(ancestor)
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

    private fun keptKey(address: TileAddress) = KeptTileKey(source, address.z, address.x, address.y)

    private companion object {
        /** How many zooms up a tile held offline is still drawn from, as MapLibre would overzoom it. */
        const val MAX_OVERZOOM_LEVELS = 4
    }
}
