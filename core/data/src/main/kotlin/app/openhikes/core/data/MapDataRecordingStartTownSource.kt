package app.openhikes.core.data

import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.RecordingStartTown
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingStartTownSource
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.VectorTileFetchResult
import app.openhikes.core.network.VectorTileNetworkClient
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Names the town a recording started in from the map's own basemap tiles ([RecordingStartTown]),
 * never from a geocoding service.
 *
 * A downloaded area answers on the device, with nothing sent. Where no download covers the start,
 * the same tiles are fetched from `tiles.openhikes.app`, the server the map itself draws from,
 * through [VectorTileNetworkClient], which asks nothing when the interactive network policy refuses
 * (offline, or a metered network under Data Saver) and answers a tile the map already loaded from
 * memory. What reaches the server is a request for four tiles, each about 20 km across, the same
 * kind of request the map makes to draw the area: no coordinate, no name, no identifier.
 *
 * UI tests leave it dormant, so their walks keep their time-of-day names.
 */
@Singleton
internal class MapDataRecordingStartTownSource internal constructor(
    private val offlineArchives: OfflineTileArchiveSource,
    private val fetchOnline: suspend (TileAddress) -> ByteArray?,
    private val launchConfigHolder: LaunchConfigHolder,
    private val ioDispatcher: CoroutineDispatcher,
    private val language: () -> String
) : RecordingStartTownSource {
    @Inject
    constructor(
        offlineArchives: OfflineTileArchiveSource,
        networkClient: VectorTileNetworkClient,
        launchConfigHolder: LaunchConfigHolder,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(
        offlineArchives = offlineArchives,
        fetchOnline = { address -> (networkClient.fetchBasemapTile(address) as? VectorTileFetchResult.Tile)?.bytes },
        launchConfigHolder = launchConfigHolder,
        ioDispatcher = ioDispatcher,
        language = { Locale.getDefault().language }
    )

    override suspend fun townName(start: GeoCoordinate): String? {
        if (launchConfigHolder.current.value.isUiTesting) return null
        return withContext(ioDispatcher) {
            val tiles = LinkedHashMap<TileAddress, ByteArray>()
            for (address in RecordingStartTown.tilesAround(start)) {
                val bytes = runCatching { offlineArchives.readBasemapTile(address) }.getOrNull()
                    ?: runCatching { fetchOnline(address) }.getOrNull()
                if (bytes != null) tiles[address] = bytes
            }
            RecordingStartTown.townName(tiles, start, language())
        }
    }
}
