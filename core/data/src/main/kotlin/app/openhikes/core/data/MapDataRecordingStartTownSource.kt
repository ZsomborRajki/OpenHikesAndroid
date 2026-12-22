package app.openhikes.core.data

import android.os.LocaleList
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.RecordingStartTown
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapNameLanguage
import app.openhikes.core.model.RecordingStartTownSource
import app.openhikes.core.model.TileAddress
import app.openhikes.core.network.VectorTileFetchResult
import app.openhikes.core.network.VectorTileNetworkClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Names the town a recording started in from the map's own basemap tiles ([RecordingStartTown]),
 * never from a geocoding service.
 *
 * A downloaded area answers on the device, with nothing sent. Where no download covers the start,
 * the same tiles are fetched from `tiles.openhikes.app`, the server the map itself draws from,
 * through [VectorTileNetworkClient], which asks nothing when the interactive network policy refuses
 * (offline, or a metered network under Data Saver) and answers a tile fetched in the last week from
 * the copy it kept, whatever the network. The whole lookup is given [LOOKUP_TIMEOUT_MILLIS]: a
 * trailhead with a signal too weak to finish in that time has no town, rather than a question that
 * stays out for the whole walk. What reaches the server is a request for four tiles, each about
 * 20 km across, the same kind of request the map makes to draw the area: no coordinate, no name, no
 * identifier.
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
        // The map's own names are in this language (`rememberOpenHikesLabelSpec`), so the town is too.
        language = { MapNameLanguage.resolve(LocaleList.getDefault().toLanguageTags().split(',')) }
    )

    override suspend fun townName(start: GeoCoordinate): String? {
        if (launchConfigHolder.current.value.isUiTesting) return null
        return withContext(ioDispatcher) {
            val tiles = withTimeoutOrNull(LOOKUP_TIMEOUT_MILLIS) {
                val read = LinkedHashMap<TileAddress, ByteArray>()
                for (address in RecordingStartTown.tilesAround(start)) {
                    val bytes = runCatching { offlineArchives.readBasemapTile(address) }.getOrNull()
                        ?: fetch(address)
                    if (bytes != null) read[address] = bytes
                }
                read
            }
            tiles?.let { RecordingStartTown.townName(it, start, language()) }
        }
    }

    private suspend fun fetch(address: TileAddress): ByteArray? {
        val attempt = runCatching { fetchOnline(address) }
        // A lookup that ran out of time or whose recording ended stops here, not at the next tile.
        (attempt.exceptionOrNull() as? CancellationException)?.let { throw it }
        return attempt.getOrNull()
    }

    companion object {
        /** How long the four tiles may take together, from the device or the network. */
        const val LOOKUP_TIMEOUT_MILLIS = 30_000L
    }
}
