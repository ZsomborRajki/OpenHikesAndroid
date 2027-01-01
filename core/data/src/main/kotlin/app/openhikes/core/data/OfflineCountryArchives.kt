package app.openhikes.core.data

import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.pmtiles.PMTilesArchive
import app.openhikes.core.model.ElevationSquare
import app.openhikes.core.model.ElevationSquareGrid
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.PlaceSquare
import app.openhikes.core.model.PlaceSquareGrid
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TrailCell
import app.openhikes.core.model.TrailCellGrid
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The area's id settles equal builds, so that a border is drawn alike whatever order the index has. */
private val NEWEST_BUILD_FIRST =
    compareByDescending<InstalledCountryRecord> { it.country.build }.thenBy { it.country.id }

/**
 * Holds opened [PMTilesArchive] handles for all currently installed offline countries.
 *
 * Reopening runs off the main thread; any file that fails to open is reported back in the
 * unopenable map without modifying or deleting files on disk.
 */
@Singleton
class OfflineCountryArchives @Inject constructor() :
    OfflineTileArchiveSource,
    Closeable {
    private val lock = Any()
    private val reopenLock = Any()
    private val revisionCounter = AtomicLong(0L)
    private val revisionState = MutableStateFlow(0L)
    private val maxBasemapZoomState = MutableStateFlow(0)
    private val maxExtrasZoomState = MutableStateFlow(0)
    private var openedCountries: List<OpenedCountry> = emptyList()

    override val archiveRevision: StateFlow<Long> = revisionState.asStateFlow()
    override val maximumBasemapZoom: StateFlow<Int> = maxBasemapZoomState.asStateFlow()
    override val maximumExtrasZoom: StateFlow<Int> = maxExtrasZoomState.asStateFlow()

    /**
     * Reopens archives for [records] from [store], atomically swaps the active handle list,
     * closes replaced handles, and returns any unopenable roles keyed by country id.
     * The newest build comes first, so wherever two areas downloaded a refresh apart hold the same
     * tile or square, every reader gets it as the newer one has it.
     * Keep serving the old handles until [commit] accepts the replacements and persists the index.
     * Throwing [IOException] from [commit] discards the replacements.
     */
    fun reopen(
        records: List<InstalledCountryRecord>,
        store: OfflineCountryStore,
        commit: (Map<String, Set<OfflineFileRole>>) -> Unit = {}
    ): Map<String, Set<OfflineFileRole>> = synchronized(reopenLock) {
        // One reopen at a time, so each takes the next revision and the routing files it kept.
        val nextOpened = ArrayList<OpenedCountry>(records.size)
        val unopenable = LinkedHashMap<String, Set<OfflineFileRole>>()
        val nextRevision = revisionCounter.get() + 1L
        val routingSince = synchronized(lock) {
            openedCountries.mapNotNull { country ->
                country.routingFile?.let { it to country.routingSince }
            }.toMap()
        }

        for (record in records.sortedWith(NEWEST_BUILD_FIRST)) {
            openCountry(record, store, unopenable, firstOpenedAt = { file -> routingSince[file] ?: nextRevision })
                ?.let(nextOpened::add)
        }

        try {
            commit(unopenable)
        } catch (failure: IOException) {
            nextOpened.forEach { it.close() }
            throw failure
        }
        val nextMaxBasemapZoom = nextOpened.maxOfOrNull { country ->
            maxOf(country.basemap.header.maximumZoom, country.detail?.header?.maximumZoom ?: 0)
        } ?: 0
        val nextMaxExtrasZoom = nextOpened.maxOfOrNull { country ->
            maxOf(country.extras?.header?.maximumZoom ?: 0, country.detailExtras?.header?.maximumZoom ?: 0)
        } ?: 0

        val previous = synchronized(lock) {
            val old = openedCountries
            openedCountries = nextOpened
            old
        }
        previous.forEach { it.close() }
        maxBasemapZoomState.value = nextMaxBasemapZoom
        maxExtrasZoomState.value = nextMaxExtrasZoom
        revisionCounter.set(nextRevision)
        revisionState.value = nextRevision
        unopenable
    }

    /**
     * Opens [record]'s files, or `null` without a basemap, noting roles that would not open in
     * [unopenable]. [firstOpenedAt] says when its routing file was first opened.
     */
    private fun openCountry(
        record: InstalledCountryRecord,
        store: OfflineCountryStore,
        unopenable: MutableMap<String, Set<OfflineFileRole>>,
        firstOpenedAt: (String) -> Long
    ): OpenedCountry? {
        val failedRoles = LinkedHashSet<OfflineFileRole>()
        val archivesByRole = HashMap<OfflineFileRole, PMTilesArchive>()
        for (file in record.files) {
            val opened = runCatching { PMTilesArchive.open(store.fileFor(file)) }.getOrNull()
            if (opened != null) {
                archivesByRole[file.role] = opened
            } else {
                failedRoles.add(file.role)
            }
        }
        if (failedRoles.isNotEmpty()) {
            unopenable[record.country.id] = failedRoles
        }
        val basemap = archivesByRole[OfflineFileRole.BASEMAP]
        if (basemap == null) {
            archivesByRole.values.forEach { runCatching { it.close() } }
            return null
        }
        val routingFile = record.files
            .firstOrNull { it.role == OfflineFileRole.ROUTING }
            ?.takeIf { archivesByRole[OfflineFileRole.ROUTING] != null }
            ?.let { "${it.path}#${it.sha256}" }
        return OpenedCountry(
            id = record.country.id,
            bounds = record.country.bounds,
            basemap = basemap,
            extras = archivesByRole[OfflineFileRole.EXTRAS],
            detail = archivesByRole[OfflineFileRole.DETAIL],
            detailExtras = archivesByRole[OfflineFileRole.DETAIL_EXTRAS],
            elevation = archivesByRole[OfflineFileRole.ELEVATION],
            trails = archivesByRole[OfflineFileRole.TRAILS],
            routing = archivesByRole[OfflineFileRole.ROUTING],
            places = archivesByRole[OfflineFileRole.PLACES],
            routingFile = routingFile,
            routingSince = routingFile?.let(firstOpenedAt) ?: 0L
        )
    }

    override fun readBasemapTile(address: TileAddress): ByteArray? =
        readTile(address = address, pickPrimary = { it.detail }, pickFallback = { it.basemap })

    override fun readExtrasTile(address: TileAddress): ByteArray? =
        readTile(address = address, pickPrimary = { it.detailExtras }, pickFallback = { it.extras })

    override fun containsTile(address: TileAddress): Boolean {
        if (!address.isValid) return false
        val tileBox = address.toGeoBoundingBox()
        return synchronized(lock) {
            for (country in openedCountries) {
                if (!country.bounds.intersects(tileBox)) continue
                if (archiveContains(country.detail, address) || archiveContains(country.basemap, address)) {
                    return@synchronized true
                }
            }
            false
        }
    }

    fun elevationSquares(squares: List<ElevationSquare>): Map<ElevationSquare, ByteArray> =
        readSquares(squares, archiveOf = { it.elevation }) { square ->
            TileAddress(z = ElevationSquareGrid.ARCHIVE_ZOOM, x = square.column, y = square.row)
        }

    fun trailCells(cells: List<TrailCell>): Map<TrailCell, ByteArray> =
        readSquares(cells, archiveOf = { it.trails }) { cell ->
            TileAddress(z = TrailCellGrid.ARCHIVE_ZOOM, x = cell.column, y = cell.row)
        }

    /**
     * Raw `OHGS` bytes of the z12 trail graph [region] where an installed area's routing archive
     * holds it, an empty region included, or `null` where none does. Whether an area holds a region
     * is its routing file's to say, never its map bounds, which are cut with a narrower margin.
     */
    fun trailGraphSquare(region: TrailGraphRegion): ByteArray? {
        if (region.zoom != TrailGraphSquareGrid.REGION_ZOOM) return null
        return readSquares(listOf(region), archiveOf = { it.routing }, tileOf = TrailGraphRegion::toTileAddress)[region]
    }

    /**
     * Whether a routing file opened after [revision] holds any of [regions]: an area installed since,
     * or one whose routing file was replaced by an update. An area removed since adds no path, and a
     * file that was open at [revision] already answered then, so neither counts.
     */
    fun routingGainedSince(revision: Long, regions: Collection<TrailGraphRegion>): Boolean {
        if (regions.isEmpty()) return false
        return synchronized(lock) {
            openedCountries.any { country ->
                country.routingSince > revision &&
                    regions.any { region -> archiveContains(country.routing, region.toTileAddress()) }
            }
        }
    }

    /**
     * Raw `OHPS` bytes of each of [squares] an installed area's places archive holds, an empty
     * square included. A square missing from the answer is one no downloaded area covers.
     */
    fun placeSquares(squares: List<PlaceSquare>): Map<PlaceSquare, ByteArray> =
        readSquares(squares, archiveOf = { it.places }) { square ->
            TileAddress(z = PlaceSquareGrid.ARCHIVE_ZOOM, x = square.column, y = square.row)
        }

    /**
     * Reads each of [keys] out of the first area whose [archiveOf] file holds it.
     */
    private fun <K> readSquares(
        keys: List<K>,
        archiveOf: (OpenedCountry) -> PMTilesArchive?,
        tileOf: (K) -> TileAddress
    ): Map<K, ByteArray> {
        if (keys.isEmpty()) return emptyMap()
        return synchronized(lock) {
            val archives = openedCountries.mapNotNull(archiveOf)
            if (archives.isEmpty()) return@synchronized emptyMap()
            val found = LinkedHashMap<K, ByteArray>()
            for (key in keys.distinct()) {
                val tile = tileOf(key)
                val bytes = archives.firstNotNullOfOrNull { archive ->
                    runCatching { archive.tile(z = tile.z, x = tile.x, y = tile.y) }.getOrNull()
                }
                if (bytes != null) {
                    found[key] = bytes
                }
            }
            found
        }
    }

    override fun close() {
        val previous = synchronized(lock) {
            val old = openedCountries
            openedCountries = emptyList()
            old
        }
        previous.forEach { it.close() }
        maxBasemapZoomState.value = 0
        maxExtrasZoomState.value = 0
    }

    private fun readTile(
        address: TileAddress,
        pickPrimary: (OpenedCountry) -> PMTilesArchive?,
        pickFallback: (OpenedCountry) -> PMTilesArchive?
    ): ByteArray? {
        if (!address.isValid) return null
        val tileBox = address.toGeoBoundingBox()
        return synchronized(lock) {
            for (country in openedCountries) {
                if (!country.bounds.intersects(tileBox)) continue
                val primaryBytes = readFromArchive(pickPrimary(country), address)
                if (primaryBytes != null) return@synchronized primaryBytes
                val fallbackBytes = readFromArchive(pickFallback(country), address)
                if (fallbackBytes != null) return@synchronized fallbackBytes
            }
            null
        }
    }

    private fun readFromArchive(archive: PMTilesArchive?, address: TileAddress): ByteArray? {
        if (archive == null || address.z !in archive.header.minimumZoom..archive.header.maximumZoom) {
            return null
        }
        return runCatching { archive.tile(address.z, address.x, address.y) }.getOrNull()
    }

    private fun archiveContains(archive: PMTilesArchive?, address: TileAddress): Boolean {
        if (archive == null || address.z !in archive.header.minimumZoom..archive.header.maximumZoom) {
            return false
        }
        return runCatching { archive.contains(address.z, address.x, address.y) }.getOrDefault(false)
    }

    @Suppress("LongParameterList")
    private class OpenedCountry(
        val id: String,
        val bounds: OfflineBounds,
        val basemap: PMTilesArchive,
        val extras: PMTilesArchive?,
        val detail: PMTilesArchive?,
        val detailExtras: PMTilesArchive?,
        val elevation: PMTilesArchive?,
        val trails: PMTilesArchive?,
        val routing: PMTilesArchive?,
        val places: PMTilesArchive?,
        /** What the routing file is, its path and digest, so a reopen tells a kept file from a new one. */
        val routingFile: String? = null,
        /** The revision the routing file was first opened at. */
        val routingSince: Long = 0L
    ) : Closeable {
        override fun close() {
            runCatching { basemap.close() }
            runCatching { extras?.close() }
            runCatching { detail?.close() }
            runCatching { detailExtras?.close() }
            runCatching { elevation?.close() }
            runCatching { trails?.close() }
            runCatching { routing?.close() }
            runCatching { places?.close() }
        }
    }
}
