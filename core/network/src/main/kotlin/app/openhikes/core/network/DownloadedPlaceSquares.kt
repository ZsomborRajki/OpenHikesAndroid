package app.openhikes.core.network

import app.openhikes.core.model.PlaceSquare

/**
 * The places a downloaded offline area brought: every 1° square of its places archive, read by
 * [PlaceSquareDataSource] before its disk cache, the tile server, and Overpass so *Search This
 * Area*, *Places Around Trail*, and *Places Nearby* answer there with no signal.
 *
 * A seam rather than the offline archives themselves, which live in `:core:data`, so tests hand the
 * data source squares of their own.
 */
fun interface DownloadedPlaceSquares {
    /**
     * Raw `OHPS` bytes of each of [squares] a downloaded area's places file holds, an empty square
     * included. A square missing from the answer is one no download covers (newest build wins where
     * areas overlap).
     */
    suspend fun placeSquares(squares: List<PlaceSquare>): Map<PlaceSquare, ByteArray>
}
