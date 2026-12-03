package app.openhikes.core.data

import app.openhikes.core.model.TrailCell
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local curated OSM hiking trail cells (`OHTC` v1) bundled inside downloaded offline countries,
 * read ahead of the disk cache and remote tile server so Community finds waymarked trails offline.
 */
fun interface DownloadedTrailCells {
    /**
     * Returns raw `OHTC` bytes for each cell in [cells] covered by any installed offline country
     * trails archive (newest build wins when areas overlap). Missing keys mean no downloaded
     * country holds that cell.
     */
    suspend fun trailCells(cells: List<TrailCell>): Map<TrailCell, ByteArray>
}

/**
 * Production [DownloadedTrailCells] ensuring installed offline country archives are prepared on
 * disk before reading so cold-start Community searches never race ahead of archive startup.
 */
@Singleton
internal class OfflineCountryTrailCells @Inject constructor(
    private val offlineCountryRepository: OfflineCountryRepository,
    private val archives: OfflineCountryArchives
) : DownloadedTrailCells {
    override suspend fun trailCells(cells: List<TrailCell>): Map<TrailCell, ByteArray> {
        offlineCountryRepository.ensurePrepared()
        return archives.trailCells(cells)
    }
}
