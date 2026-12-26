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
 * Thrown by OpenHikes tile providers when a tile cannot currently be read, for want of a connection
 * or because its server failed, rather than answering an empty tile: that would be drawn over the
 * tiles of other zooms MapLibre shows in its place.
 *
 * MapLibre does not ask again for a tile that failed while it is in view. [LiveMapTileRetries] does
 * for the live map, and [MissingMapTiles] once a connection is back.
 *
 * @property isOffline whether no request was allowed: no connection, or Data Saver.
 * @property pausedForMillis how long its server is still left alone, when that is why it was not asked.
 */
class TileUnavailableException(
    override val message: String,
    val isOffline: Boolean = false,
    val pausedForMillis: Long? = null
) : IOException(message)

/**
 * Resolves OpenHikes Protomaps basemap vector tiles offline-first from installed local country
 * `.pmtiles` archives, then from the tiles browsed before or `tiles.openhikes.app`
 * ([VectorTileNetworkClient]), and from the tiles [keptTiles] kept near a hike when neither has one.
 */
@Singleton
class OpenHikesBasemapTileProvider @Inject constructor(
    offlineArchives: OfflineTileArchiveSource,
    networkClient: VectorTileNetworkClient,
    keptTiles: KeptVectorTiles
) : VectorTileProvider {
    private val resolver = VectorTileResolver(
        source = KeptTileSource.OPENHIKES_BASEMAP,
        readCountry = offlineArchives::readBasemapTile,
        fetch = networkClient::fetchBasemapTile,
        readBrowsed = networkClient::heldBasemapTile,
        keptTiles = keptTiles
    )

    override suspend fun loadTile(tile: TileCoordinate): ByteArray = resolver.resolve(tile)

    /** This provider for one set of the live map's sources, noting in [missingTiles] what it could not answer. */
    internal fun notingIn(missingTiles: MissingMapTiles): VectorTileProvider = resolver.notingIn(missingTiles)

    /** This provider for a picture of the map: what it fetches is not offered for keeping near a hike. */
    internal fun forPictures(onDeviceOnly: () -> Boolean = { false }): VectorTileProvider =
        resolver.forPictures(onDeviceOnly)

    /** Whether this device can draw [tile] at its own zoom with no connection. */
    internal suspend fun holds(tile: TileAddress): Boolean = resolver.holds(tile)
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
    keptTiles: KeptVectorTiles
) : VectorTileProvider {
    private val resolver = VectorTileResolver(
        source = KeptTileSource.OPENHIKES_EXTRAS,
        readCountry = offlineArchives::readExtrasTile,
        fetch = networkClient::fetchExtrasTile,
        readBrowsed = networkClient::heldExtrasTile,
        keptTiles = keptTiles
    )

    override suspend fun loadTile(tile: TileCoordinate): ByteArray = resolver.resolve(tile)

    /** This provider for one set of the live map's sources, noting in [missingTiles] what it could not answer. */
    internal fun notingIn(missingTiles: MissingMapTiles): VectorTileProvider = resolver.notingIn(missingTiles)

    /** This provider for a picture of the map: what it fetches is not offered for keeping near a hike. */
    internal fun forPictures(onDeviceOnly: () -> Boolean = { false }): VectorTileProvider =
        resolver.forPictures(onDeviceOnly)

    /** Whether this device can draw [tile] at its own zoom with no connection. */
    internal suspend fun holds(tile: TileAddress): Boolean = resolver.holds(tile)
}

/**
 * A downloaded country answers first, and what it holds is never kept: it is there offline already.
 * Otherwise a tile browsed before or the network answers, and that tile is offered for keeping;
 * when neither can, a tile kept near a hike answers before the tile counts as unavailable. A
 * picture of the map ([forPictures]) offers nothing: only what the map on screen drew is kept.
 *
 * With no connection, a tile that nothing on the device holds is drawn from the nearest ancestor
 * something does hold, up to [MAX_OVERZOOM_LEVELS] zooms up, as MapLibre overzooms past a source's
 * deepest zoom ([MvtOverzoom]). The map asks for the OpenHikes server's deepest zoom offline too,
 * so its sources stay the same ones when the signal drops, and this is what draws that zoom where
 * only a shallower one is held: a country downloaded without its extra detail, or ground looked at
 * or kept only from further out.
 *
 * A tile answered by neither a country nor the archive in use is noted for the live map
 * ([notingIn]), which asks for it again once there is a connection. A tile kept near a hike is
 * among them: it answers only where nothing fetched in the last week does, so it may be long out of
 * date. So is an older archive's copy, and neither is offered for keeping.
 *
 * While the server fails, [LiveMapTileRetries] leaves both alone: the ground is drawn, so asking
 * every few minutes would cost the hiker data for nothing they would notice.
 */
private class VectorTileResolver(
    private val source: KeptTileSource,
    private val readCountry: (TileAddress) -> ByteArray?,
    private val fetch: suspend (TileAddress, () -> Boolean) -> VectorTileFetchResult,
    private val readBrowsed: suspend (TileAddress) -> ByteArray?,
    private val keptTiles: KeptVectorTiles
) {
    fun notingIn(missingTiles: MissingMapTiles) = VectorTileProvider { tile ->
        val asked = missingTiles.asked()
        resolve(tile, onMissing = { missingTiles.note(asked) })
    }

    // Enforce a background walk's restriction at every tile read. A preflight check cannot
    // cover extra tiles the renderer asks for, or a cache cleared after that check.
    fun forPictures(onDeviceOnly: () -> Boolean) = VectorTileProvider { tile ->
        if (onDeviceOnly()) {
            val address = tile.toTileAddress()
            if (!address.isValid) {
                EMPTY_TILE
            } else {
                held(address)
                    ?: throw TileUnavailableException("No local tile for $address", isOffline = true)
            }
        } else {
            resolve(tile, offersForKeeping = false, onDeviceOnly = onDeviceOnly)
        }
    }

    suspend fun holds(address: TileAddress): Boolean = held(address) != null

    private suspend fun held(address: TileAddress): ByteArray? =
        readCountry(address) ?: readBrowsed(address) ?: keptTiles.read(keptKey(address))

    suspend fun resolve(
        tile: TileCoordinate,
        offersForKeeping: Boolean = true,
        onDeviceOnly: () -> Boolean = { false },
        onMissing: () -> Unit = {}
    ): ByteArray {
        val address = tile.toTileAddress()
        return if (address.isValid) {
            readCountry(address) ?: resolveUndownloaded(address, offersForKeeping, onDeviceOnly, onMissing)
        } else {
            EMPTY_TILE
        }
    }

    private suspend fun resolveUndownloaded(
        address: TileAddress,
        offersForKeeping: Boolean,
        onDeviceOnly: () -> Boolean,
        onMissing: () -> Unit
    ): ByteArray {
        val fetched = fetch(address, onDeviceOnly)
        val isCurrent = fetched == VectorTileFetchResult.Missing ||
            (fetched is VectorTileFetchResult.Tile && !fetched.isOutdated)
        if (!isCurrent) onMissing()
        return when (fetched) {
            is VectorTileFetchResult.Tile ->
                fetched.bytes.also { if (isCurrent && offersForKeeping) keptTiles.offer(keptKey(address), it) }

            VectorTileFetchResult.Missing -> EMPTY_TILE
            VectorTileFetchResult.Offline -> keptTiles.read(keptKey(address)) ?: drawnFromAncestor(address)
                ?: throw TileUnavailableException("Offline and nothing on this device holds $address", isOffline = true)

            VectorTileFetchResult.Unavailable, VectorTileFetchResult.Refused, is VectorTileFetchResult.Paused ->
                keptTiles.read(keptKey(address)) ?: throw TileUnavailableException(
                    message = "Transient vector tile failure ($fetched) for $address",
                    pausedForMillis = (fetched as? VectorTileFetchResult.Paused)?.remainingMillis
                )
        }
    }

    /** [address] cut from the nearest ancestor a country, the tiles kept or those browsed hold, or `null`. */
    private suspend fun drawnFromAncestor(address: TileAddress): ByteArray? {
        val shallowest = (address.z - MAX_OVERZOOM_LEVELS).coerceAtLeast(0)
        for (z in address.z - 1 downTo shallowest) {
            val ancestor = address.overzoomedTo(z)
            val bytes = readCountry(ancestor) ?: keptTiles.read(keptKey(ancestor))
                ?: readBrowsed(ancestor)?.takeIf { it.isNotEmpty() }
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
