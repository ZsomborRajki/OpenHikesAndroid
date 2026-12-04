package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor

/**
 * Sampled and smoothed terrain height grid covering a single Web Mercator map [tile] plus the
 * exact [margin] needed for seam-free shading, broad range smoothing, and contour tracing across
 * adjacent tiles and Copernicus latitude bands.
 *
 * Ports iOS `ReliefHeights.swift`.
 */
class ReliefHeights(
    val tile: TileAddress,
    val side: Int,
    val margin: Int,
    val heights: FloatArray,
    val broad: FloatArray,
    val metersPerSample: FloatArray
) {
    /** Total samples per row and column (`side + 2 * margin`). */
    val width: Int
        get() = side + 2 * margin

    /**
     * Coordinate frame for one tile's sampled height grid including margins.
     */
    data class Frame(val tile: TileAddress, val side: Int, val margin: Int) {
        val worldSamples: Double
            get() = side.toDouble() * (1L shl tile.z).toDouble()

        val width: Int
            get() = side + 2 * margin

        fun latitude(row: Int, offset: Double = MIDDLE): Double {
            val unitY = (tile.y.toDouble() * side + (row - margin).toDouble() + offset) / worldSamples
            return Mercator.latitude(unitY.coerceIn(0.0, 1.0))
        }

        fun longitude(column: Int, offset: Double = MIDDLE): Double {
            val unitX = (tile.x.toDouble() * side + (column - margin).toDouble() + offset) / worldSamples
            return Mercator.longitude(unitX)
        }

        fun metersPerSample(row: Int): Double {
            val latRad = latitude(row) * PI / HALF_TURN_DEGREES
            return Mercator.EQUATORIAL_CIRCUMFERENCE_METERS * cos(latRad) / worldSamples
        }

        companion object {
            const val MIDDLE = 0.5
        }
    }

    companion object {
        /** Shallowest zoom level shaded with on-device relief (wider tiles span too many squares). */
        const val MINIMUM_ZOOM = 11

        /** Zoom level whose 256×256 grid every deeper zoom shares without oversampling 30 m DEM posts. */
        const val NATIVE_ZOOM = 14

        /** Margin beyond both smoothings: 1 sample for slope + 3 samples for smooth image scaling. */
        const val PICTURE_MARGIN = 4

        private const val NATIVE_SIDE = 256
        private const val SMALLEST_SIDE = 4
        private const val SUPERSAMPLED_BELOW_ZOOM = 12
        private const val MARGIN_PASSES = 4
        private const val POST_SHARE = 0.5
        private const val HALF_TURN_DEGREES = 180.0
        private const val FULL_TURN_DEGREES = 360.0
        private val GENERALIZATIONS = doubleArrayOf(1.3, 1.1, 0.9, 0.7)

        fun side(zoom: Int): Int = maxOf(NATIVE_SIDE ushr maxOf(zoom - NATIVE_ZOOM, 0), SMALLEST_SIDE)

        fun supersampling(zoom: Int): Int = if (zoom < SUPERSAMPLED_BELOW_ZOOM) 2 else 1

        fun generalization(zoom: Int): Double {
            val index = (zoom - MINIMUM_ZOOM).coerceIn(0, GENERALIZATIONS.lastIndex)
            return GENERALIZATIONS[index]
        }

        /**
         * Per-row smoothing sigma (in samples) computed strictly from that row's own latitude so
         * adjacent tiles straddling a Copernicus latitude-band change (e.g. 50°N) agree identically.
         */
        fun smoothing(row: Int, frame: Frame): ReliefSmoothing.RowSigma {
            val latitude = frame.latitude(row)
            val tileSouth = floor(latitude).toInt()
            val postsPerDegLon = ElevationSquareGrid.postsPerDegreeOfLongitude(tileSouth).toDouble()
            val postAcross = frame.worldSamples / (FULL_TURN_DEGREES * postsPerDegLon)
            val postDown = frame.worldSamples /
                (FULL_TURN_DEGREES * ElevationSquareGrid.POSTS_PER_DEGREE_LATITUDE) /
                cos(latitude * PI / HALF_TURN_DEGREES)
            val least = generalization(frame.tile.z)
            return ReliefSmoothing.RowSigma(
                across = maxOf(postAcross * POST_SHARE, least),
                down = maxOf(postDown * POST_SHARE, least)
            )
        }

        /**
         * Iteratively computes the tile's [Frame] until its margin holds the widest row smoothing,
         * broad smoothing reach, and [PICTURE_MARGIN].
         */
        fun frame(tile: TileAddress): Frame {
            val tileSide = side(tile.z)
            var current = Frame(tile = tile, side = tileSide, margin = 0)
            repeat(MARGIN_PASSES) {
                var widest = 0
                for (row in 0 until current.width) {
                    val sigma = smoothing(row, current)
                    widest = maxOf(widest, ReliefSmoothing.reach(maxOf(sigma.across, sigma.down)))
                }
                val neededMargin = widest + ReliefSmoothing.BROAD_REACH + PICTURE_MARGIN
                if (neededMargin <= current.margin) return current
                current = Frame(tile = tile, side = tileSide, margin = neededMargin)
            }
            return current
        }

        /**
         * Sorted unique [ElevationSquare]s required to sample [tile] and its smoothing margins.
         */
        fun squaresUnder(tile: TileAddress): List<ElevationSquare> = ElevationMosaic.Span.from(frame(tile)).squares

        /**
         * Samples and smooths [tile] from decoded [squares]. Returns `null` when a required square
         * is missing unless [leavingMissingUnknown] is `true`.
         */
        fun sample(
            tile: TileAddress,
            squares: Map<ElevationSquare, ElevationSquarePosts?>,
            leavingMissingUnknown: Boolean = false
        ): ReliefHeights? {
            val tileFrame = frame(tile)
            val mosaic = ElevationMosaic.build(
                span = ElevationMosaic.Span.from(tileFrame),
                squares = squares,
                leavingMissingUnknown = leavingMissingUnknown
            ) ?: return null
            return fromMosaic(tileFrame, mosaic)
        }

        fun fromMosaic(frame: Frame, mosaic: ElevationMosaic): ReliefHeights {
            val fine = supersampling(frame.tile.z)
            val width = frame.width
            val sampled = sampleGrid(frame, mosaic, fine, width)
            val sigmas = List(width) { row -> smoothing(row, frame) }
            val smoothed = ReliefSmoothing.smoothed(sampled, width, sigmas)
            val broad = ReliefSmoothing.broad(smoothed, width)
            val meters = FloatArray(width) { row -> frame.metersPerSample(row).toFloat() }
            return ReliefHeights(
                tile = frame.tile,
                side = frame.side,
                margin = frame.margin,
                heights = smoothed,
                broad = broad,
                metersPerSample = meters
            )
        }

        private fun sampleGrid(frame: Frame, mosaic: ElevationMosaic, fine: Int, width: Int): FloatArray {
            val sampled = FloatArray(width * width)
            val fineWidth = width * fine
            val longitudes = DoubleArray(fineWidth) { index ->
                frame.longitude(
                    column = index / fine,
                    offset = ((index % fine).toDouble() + Frame.MIDDLE) / fine.toDouble()
                )
            }
            val rowScratch = FloatArray(fineWidth)
            val share = 1f / (fine * fine).toFloat()
            for (row in 0 until width) {
                val rowOffset = row * width
                for (part in 0 until fine) {
                    val lat = frame.latitude(
                        row = row,
                        offset = (part.toDouble() + Frame.MIDDLE) / fine.toDouble()
                    )
                    mosaic.sampleRowInto(lat, longitudes, rowScratch)
                    accumulateSubRow(rowScratch, sampled, rowOffset, width, fine, share)
                }
            }
            return sampled
        }

        private fun accumulateSubRow(
            subRow: FloatArray,
            destination: FloatArray,
            rowOffset: Int,
            width: Int,
            fine: Int,
            share: Float
        ) {
            if (fine == 1) {
                for (column in 0 until width) {
                    destination[rowOffset + column] = subRow[column]
                }
            } else {
                for (column in 0 until width) {
                    var sum = 0f
                    val base = column * fine
                    for (step in 0 until fine) {
                        sum += subRow[base + step]
                    }
                    destination[rowOffset + column] += sum * share
                }
            }
        }
    }
}
