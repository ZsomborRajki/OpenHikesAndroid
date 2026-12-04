package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Test

class ReliefHeightsTest {
    private val alps = TileAddress(z = 13, x = 4390, y = 2857)
    private val northOfFifty = TileAddress(z = 14, x = 9056, y = 5556)
    private val southOfFifty = TileAddress(z = 14, x = 9056, y = 5557)

    private fun plane(latitude: Double, longitude: Double): Double =
        1500.0 + (latitude - 47.6) * 20_000.0 + (longitude - 12.95) * 10_000.0

    @Test
    fun sideHalvesPastZoom14DownToMinimum() {
        for (zoom in 11..14) {
            assertThat(ReliefHeights.side(zoom)).isEqualTo(256)
        }
        assertThat(ReliefHeights.side(15)).isEqualTo(128)
        assertThat(ReliefHeights.side(16)).isEqualTo(64)
        assertThat(ReliefHeights.side(19)).isEqualTo(8)
        assertThat(ReliefHeights.side(22)).isEqualTo(4)
    }

    @Test
    fun closerTilesShareZoom14GridCoordinates() {
        val wide = ReliefHeights.frame(TileAddress(z = 14, x = 8780, y = 5714))
        val close = ReliefHeights.frame(TileAddress(z = 15, x = 17_561, y = 11_429))
        val half = wide.side / 2
        for (step in listOf(0, 1, 63, 127)) {
            assertThat(wide.longitude(wide.margin + half + step))
                .isWithin(1e-12).of(close.longitude(close.margin + step))
            assertThat(wide.latitude(wide.margin + half + step))
                .isWithin(1e-12).of(close.latitude(close.margin + step))
        }
    }

    @Test
    fun marginHoldsWidestSmoothingBroadReachAndPictureMargin() {
        val tiles = (11..18).map { z -> TileAddress(z = z, x = (1 shl z) / 2 + 3, y = (1 shl z) / 3) } +
            listOf(northOfFifty, southOfFifty, TileAddress(z = 14, x = 9000, y = 40))
        for (tile in tiles) {
            val frame = ReliefHeights.frame(tile)
            val widest = (0 until frame.width).maxOf { row ->
                val sigma = ReliefHeights.smoothing(row, frame)
                ReliefSmoothing.reach(maxOf(sigma.across, sigma.down))
            }
            val room = frame.margin - ReliefHeights.PICTURE_MARGIN - ReliefSmoothing.BROAD_REACH
            assertThat(room).isAtLeast(widest)
        }
    }

    @Test
    fun rowsSmoothByTheirOwnLatitudeBandAcrossFiftiethParallel() {
        val north = ReliefHeights.frame(northOfFifty)
        val south = ReliefHeights.frame(southOfFifty)
        val above = ReliefHeights.smoothing(north.margin + 10, north)
        val below = ReliefHeights.smoothing(north.margin + 200, north)
        val further = ReliefHeights.smoothing(south.margin + 128, south)

        assertThat(north.latitude(north.margin + 10)).isGreaterThan(50.0)
        assertThat(north.latitude(north.margin + 200)).isLessThan(50.0)
        assertThat(above.across).isWithin(0.001).of(2.427)
        assertThat(below.across).isWithin(0.001).of(1.618)
        assertThat(further.across).isEqualTo(below.across)
        assertThat(above.down).isWithin(0.02).of(below.down)
        assertThat(above.down).isGreaterThan(2.4)

        for (step in 0 until (north.margin + south.margin)) {
            val mine = ReliefHeights.smoothing(north.margin + north.side - south.margin + step, north)
            val theirs = ReliefHeights.smoothing(step, south)
            assertThat(mine).isEqualTo(theirs)
        }
    }

    @Test
    fun metersPerSampleMatchesMercatorScale() {
        val frame = ReliefHeights.frame(alps)
        val latitudeRad = frame.latitude(frame.margin + frame.side / 2) * PI / 180.0
        val expected = Mercator.EQUATORIAL_CIRCUMFERENCE_METERS * cos(latitudeRad) / (1 shl 13).toDouble() / 256.0
        val measured = frame.metersPerSample(frame.margin + frame.side / 2)
        assertThat(measured).isWithin(1e-6).of(expected)
        assertThat(measured).isAtLeast(12.0)
        assertThat(measured).isAtMost(13.5)
    }

    @Test
    fun squaresUnderCoversAllCornersAntimeridianAndZoom11Cap() {
        val squares = ReliefHeights.squaresUnder(alps)
        val frame = ReliefHeights.frame(alps)
        val corners = listOf(0 to 0, frame.width - 1 to 0, 0 to frame.width - 1, frame.width - 1 to frame.width - 1)
        for ((column, row) in corners) {
            val around = ElevationSquareGrid.postsAround(frame.latitude(row), frame.longitude(column))
            val needed = around?.posts.orEmpty().map { ElevationSquareGrid.placeOf(it).square }.distinct()
            assertThat(squares).containsAtLeastElementsIn(needed)
        }
        assertThat(squares.size).isAtMost(4)

        val lastCol = (1 shl 12) - 1
        val east = ReliefHeights.squaresUnder(TileAddress(z = 12, x = lastCol, y = 1400))
        val west = ReliefHeights.squaresUnder(TileAddress(z = 12, x = 0, y = 1400))
        val maxCol = ElevationSquareGrid.COLUMN_COUNT - 1
        assertThat(east.any { it.column == maxCol } && east.any { it.column == 0 }).isTrue()
        assertThat(west.any { it.column == maxCol } && west.any { it.column == 0 }).isTrue()
        assertThat(ReliefHeights.squaresUnder(TileAddress(z = 11, x = 1097, y = 714)).size).isAtMost(12)
    }

    @Test
    fun planeIsSampledAndNeighborsAgreeAcrossSharedEdgesAndBands() {
        val squares = buildSquares(alps, ::plane)
        val heights = checkNotNull(ReliefHeights.sample(alps, squares))
        val frame = ReliefHeights.frame(alps)
        val last = heights.margin + heights.side - 1
        for ((col, row) in listOf(heights.margin to heights.margin, 140 to 97, last to last)) {
            val expected = plane(frame.latitude(row), frame.longitude(col))
            assertThat(heights.heights[row * heights.width + col].toDouble()).isWithin(0.6).of(expected)
        }

        val rugged: (Double, Double) -> Double = { lat, lon ->
            1500.0 + 600.0 * sin(lat * 900.0) * cos(lon * 700.0)
        }
        val eastTile = TileAddress(z = alps.z, x = alps.x + 1, y = alps.y)
        val left = checkNotNull(ReliefHeights.sample(alps, buildSquares(alps, rugged)))
        val right = checkNotNull(ReliefHeights.sample(eastTile, buildSquares(eastTile, rugged)))
        for (offset in -3..2) {
            for (row in left.margin until left.margin + left.side step 16) {
                val mine = row * left.width + left.margin + left.side + offset
                val theirs = row * right.width + right.margin + offset
                assertThat(left.heights[mine]).isWithin(0.01f).of(right.heights[theirs])
                assertThat(left.broad[mine]).isWithin(0.01f).of(right.broad[theirs])
            }
        }

        val ridge: (Double, Double) -> Double = { lat, lon ->
            1200.0 + 500.0 * cos(lon * 1500.0) + 80.0 * sin(lat * 2000.0)
        }
        val upper = checkNotNull(ReliefHeights.sample(northOfFifty, buildSquares(northOfFifty, ridge)))
        val lower = checkNotNull(ReliefHeights.sample(southOfFifty, buildSquares(southOfFifty, ridge)))
        for (offset in -3..2) {
            for (step in 0 until upper.side step 16) {
                val mine = (upper.margin + upper.side + offset) * upper.width + upper.margin + step
                val theirs = (lower.margin + offset) * lower.width + lower.margin + step
                assertThat(upper.heights[mine]).isWithin(0.01f).of(lower.heights[theirs])
                assertThat(upper.broad[mine]).isWithin(0.01f).of(lower.broad[theirs])
            }
        }
    }

    @Test
    fun seaLevelMissingSquarePartialAndUnknownGroundBehavePredictably() {
        val seaTile = TileAddress(z = 12, x = 2000, y = 2048)
        val seaSquares = ReliefHeights.squaresUnder(seaTile).associateWith { null as ElevationSquarePosts? }
        val seaHeights = checkNotNull(ReliefHeights.sample(seaTile, seaSquares))
        assertThat(seaHeights.heights.all { it == 0f }).isTrue()

        val edgeTile = TileAddress(z = 13, x = 4391, y = 2857)
        val fullSquares = buildSquares(edgeTile) { _, _ -> 800.0 }.toMutableMap()
        val eastCol = fullSquares.keys.maxOf { it.column }
        fullSquares.keys.filter { it.column == eastCol }.forEach { fullSquares.remove(it) }
        assertThat(ReliefHeights.sample(edgeTile, fullSquares)).isNull()

        val partial = checkNotNull(ReliefHeights.sample(edgeTile, fullSquares, leavingMissingUnknown = true))
        val midRow = partial.width / 2
        val rowSlice = partial.heights.copyOfRange(midRow * partial.width, (midRow + 1) * partial.width)
        val knownCount = rowSlice.takeWhile { !it.isNaN() }.size
        assertThat(knownCount).isGreaterThan(partial.margin)
        assertThat(knownCount).isLessThan(partial.width - partial.margin)
        assertThat(rowSlice.drop(knownCount).all { it.isNaN() }).isTrue()

        val alpsFrame = ReliefHeights.frame(alps)
        val midLat = alpsFrame.latitude(alpsFrame.width / 2)
        val halfUnknown = checkNotNull(
            ReliefHeights.sample(alps, buildSquares(alps) { lat, _ -> if (lat > midLat) Double.NaN else 800.0 })
        )
        val w = halfUnknown.width
        val apart = 6
        assertThat((0 until w * (w / 2 - apart)).all { halfUnknown.heights[it].isNaN() }).isTrue()
        assertThat((0 until w * (w / 2 - apart)).all { halfUnknown.broad[it].isNaN() }).isTrue()
        assertThat(
            (w * (w / 2 + apart) until halfUnknown.heights.size).all {
                kotlin.math.abs(halfUnknown.heights[it] - 800f) < 0.01f
            }
        ).isTrue()
    }

    @Test
    fun gaussianSmoothingPreservesLevelGroundAndRespectsPerRowSigma() {
        val width = 31
        val sigmas = List(width) { row ->
            if (row < 16) ReliefSmoothing.RowSigma(0.6, 0.6) else ReliefSmoothing.RowSigma(3.0, 3.0)
        }
        val spikes = FloatArray(width * width)
        spikes[8 * width + 15] = 100f
        spikes[22 * width + 15] = 100f
        val smoothed = ReliefSmoothing.smoothed(spikes, width, sigmas)

        assertThat(smoothed[8 * width + 15]).isGreaterThan(3f * smoothed[22 * width + 15])
        assertThat(smoothed[8 * width + 19]).isEqualTo(0f)
        assertThat(smoothed[22 * width + 19]).isGreaterThan(0f)
        assertThat(smoothed[12 * width + 15]).isEqualTo(0f)
        assertThat(smoothed[26 * width + 15]).isGreaterThan(0f)
    }

    companion object {
        internal fun buildSquares(
            tile: TileAddress,
            heightAt: (Double, Double) -> Double
        ): Map<ElevationSquare, ElevationSquarePosts?> = ReliefHeights.squaresUnder(tile).associateWith { square ->
            buildSquarePosts(square, heightAt)
        }

        internal fun buildSquarePosts(
            square: ElevationSquare,
            heightAt: (Double, Double) -> Double
        ): ElevationSquarePosts {
            val rows = ElevationSquareGrid.ROWS_PER_SQUARE
            val cols = ElevationSquareGrid.columnsPerSquare(square.row)
            val perDegLat = ElevationSquareGrid.POSTS_PER_DEGREE_LATITUDE.toDouble()
            val perDegLon = ElevationSquareGrid.postsPerDegreeOfLongitude(
                ElevationSquareGrid.tileSouthOfSquareRow(square.row)
            ).toDouble()
            val heights = ShortArray(rows * cols)
            for (r in 0 until rows) {
                val postRow = square.row * rows + r
                val lat = 90.0 - postRow.toDouble() / perDegLat
                for (c in 0 until cols) {
                    val postCol = square.column * cols + c
                    val lon = postCol.toDouble() / perDegLon - 180.0
                    val value = heightAt(lat, lon)
                    heights[r * cols + c] = if (value.isNaN()) {
                        ElevationSquarePosts.UNKNOWN
                    } else {
                        value.roundToInt().toShort()
                    }
                }
            }
            return TestElevationPosts(rows = rows, columns = cols, heights = heights)
        }
    }

    private class TestElevationPosts(
        override val rows: Int,
        override val columns: Int,
        override val heights: ShortArray
    ) : ElevationSquarePosts
}
