package app.openhikes.core.data

import app.openhikes.core.model.PlaceSquare
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.network.DownloadedPlaceSquares
import app.openhikes.core.network.DownloadedTrailGraphSquares
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production [DownloadedTrailGraphSquares] reading installed areas' routing archives, prepared on
 * disk first so a cold-start route or recording match never races ahead of archive startup.
 */
@Singleton
internal class OfflineCountryTrailGraphSquares @Inject constructor(
    private val offlineCountryRepository: OfflineCountryRepository,
    private val archives: OfflineCountryArchives
) : DownloadedTrailGraphSquares {
    override suspend fun trailGraphSquare(region: TrailGraphRegion): ByteArray? {
        offlineCountryRepository.ensurePrepared()
        return archives.trailGraphSquare(region)
    }
}

/**
 * Production [DownloadedPlaceSquares] reading installed areas' places archives, prepared on disk
 * first so a cold-start place search never races ahead of archive startup.
 */
@Singleton
internal class OfflineCountryPlaceSquares @Inject constructor(
    private val offlineCountryRepository: OfflineCountryRepository,
    private val archives: OfflineCountryArchives
) : DownloadedPlaceSquares {
    override suspend fun placeSquares(squares: List<PlaceSquare>): Map<PlaceSquare, ByteArray> {
        offlineCountryRepository.ensurePrepared()
        return archives.placeSquares(squares)
    }
}
