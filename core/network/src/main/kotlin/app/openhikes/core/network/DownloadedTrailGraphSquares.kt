package app.openhikes.core.network

import app.openhikes.core.model.TrailGraphRegion

/**
 * The trail graph a downloaded offline area brought: every z12 region of its routing archive, read
 * by [RoutingGraphSquareDataSource] before its disk cache and the tile server so a recording is
 * matched, a walk warns of its junctions, and Trail Maker routes there with no signal.
 *
 * A seam rather than the offline archives themselves, which live in `:core:data`, so tests hand the
 * data source regions of their own.
 */
fun interface DownloadedTrailGraphSquares {
    /**
     * Raw `OHGS` bytes of [region] where a downloaded area's routing file holds it, an empty region
     * included, or `null` where no download covers it (newest build wins where areas overlap).
     */
    suspend fun trailGraphSquare(region: TrailGraphRegion): ByteArray?
}
