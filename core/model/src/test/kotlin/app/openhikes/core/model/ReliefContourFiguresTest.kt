package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReliefContourFiguresTest {
    @Test
    fun chessboardMarkingMatchesEveryOtherTile() {
        for (row in 0 until 6) {
            for (col in 0 until 6) {
                val tile = TileAddress(z = 15, x = 17_780 + col, y = 11_500 + row)
                val marked = ReliefContourFigures.mark(tile) != null
                assertThat(marked).isEqualTo((col + row) % 2 == 0)
            }
        }
    }

    @Test
    fun splitMix64ScatterMatchesIosPinnedConstantsAndStaysInsideCentralHalf() {
        val scatter = ReliefContourFigures.scatter(TileAddress(z = 16, x = 35_566, y = 23_004))
        val beside = ReliefContourFigures.scatter(TileAddress(z = 16, x = 35_567, y = 23_005))

        assertThat(scatter.across).isWithin(1e-8).of(0.354851842)
        assertThat(scatter.down).isWithin(1e-8).of(0.022039413)
        assertThat(beside.across).isNotEqualTo(scatter.across)
        assertThat(beside.down).isNotEqualTo(scatter.down)

        val uniqueMarks = HashSet<Pair<Int, Int>>()
        for (row in 0 until 8) {
            for (col in 0 until 8) {
                if ((col + row) % 2 != 0) continue
                val tile = TileAddress(z = 14, x = 8890 + col, y = 5750 + row)
                val mark = checkNotNull(ReliefContourFigures.mark(tile, tileSidePx = 256f))
                assertThat(mark.x).isAtLeast(64f)
                assertThat(mark.x).isAtMost(192f)
                assertThat(mark.y).isAtLeast(64f)
                assertThat(mark.y).isAtMost(192f)
                uniqueMarks.add(mark.x.toInt() to mark.y.toInt())
            }
        }
        assertThat(uniqueMarks.size).isEqualTo(32)
    }

    @Test
    fun seedPacksZoomColumnAndRowAtDeepestZoom() {
        val deepest = TileAddress(z = 19, x = (1 shl 19) - 1, y = (1 shl 19) - 2)
        val fieldMask = (1uL shl ReliefContourFigures.COORDINATE_BITS) - 1uL
        val seed = ReliefContourFigures.seed(deepest)

        assertThat(seed shr (2 * ReliefContourFigures.COORDINATE_BITS)).isEqualTo(19uL)
        assertThat((seed shr ReliefContourFigures.COORDINATE_BITS) and fieldMask).isEqualTo(((1 shl 19) - 1).toULong())
        assertThat(seed and fieldMask).isEqualTo(((1 shl 19) - 2).toULong())
    }

    @Test
    fun aFigureSlidesAlongItsOwnLineToReadAcrossTheSlopeWhenPossible() {
        val tile = TileAddress(15, 17_008, 11_665)
        val mark = checkNotNull(ReliefContourFigures.mark(TileAddress(16, 2 * tile.x, 2 * tile.y)))
        val side = 512
        val grid = FloatArray(side * side)
        val heights = ReliefHeights(tile, side, 0, grid, grid, FloatArray(side) { 1f })
        fun point(dx: Int, dy: Int) = ReliefContours.Point(mark.x + dx - 0.5f, mark.y + dy - 0.5f)
        fun place(points: List<ReliefContours.Point>) = ReliefContourFigures.selectPlacements(
            tile = tile,
            heights = heights,
            runs = listOf(ReliefContours.Run(1850.0, isIndex = true, points = points, isClosed = false)),
            unit = ReliefContours.Unit.METERS,
            tileSidePx = 512f,
            labelLengthPx = 24f
        ).single()

        val vertical = listOf(point(0, -40), point(0, 20))
        val upright = place(vertical)
        assertThat(upright.text).isEqualTo("1850")
        assertThat(upright.points.first().x).isWithin(0.01f).of(mark.x)
        val across = place(vertical + point(75, 20))
        assertThat(across.text).isEqualTo("1850")
        assertThat(across.points.last().x - across.points.first().x).isWithin(0.01f).of(24f)
        assertThat(across.points.all { it.y == mark.y + 20 }).isTrue()
    }

    @Test
    fun figuresRespectTheStyleZoomAndBothMarksUseTheOriginalContourGeometry() {
        assertThat(ReliefContourFigures.figure(800.0, ReliefContours.Unit.METERS)).isEqualTo("800")
        assertThat(ReliefContourFigures.figure(609.6, ReliefContours.Unit.FEET)).isEqualTo("2000")

        val side = 64
        val margin = 8
        val width = side + 2 * margin
        val values = FloatArray(width * width)
        for (r in 0 until width) {
            for (c in 0 until width) {
                values[r * width + c] = 1200f - r * 12f
            }
        }
        val tile = TileAddress(z = 14, x = 8780, y = 5714)

        val heights = ReliefHeights(
            tile = tile,
            side = side,
            margin = margin,
            heights = values,
            broad = values.copyOf(),
            metersPerSample = FloatArray(width) { 10f }
        )
        val interval = checkNotNull(ReliefContours.Look.LIGHT.interval(14, ReliefContours.Unit.METERS))
        val runs = ReliefContours.lines(heights, interval.everyMeters, interval.indexEvery)

        fun place(address: TileAddress, lines: List<ReliefContours.Run> = runs) =
            ReliefContourFigures.selectPlacements(address, heights, lines, ReliefContours.Unit.METERS, 512f, 48f)

        assertThat(place(TileAddress(11, 1097, 714))).isEmpty()
        val plain = runs.filterNot { it.isIndex }
        assertThat(place(tile, plain)).isEmpty()
        assertThat(place(TileAddress(15, 17560, 11428), plain)).hasSize(2)
        for (source in listOf(tile, tile.copy(x = tile.x + 1))) {
            val figures = place(source)
            assertThat(figures).hasSize(2)
            for ((i, placed) in figures.withIndex()) {
                assertThat(placed.isIndex).isTrue()
                assertThat(placed.text.toInt() % 100).isEqualTo(0)
                assertThat(placed.points.last().x).isGreaterThan(placed.points.first().x)
                val quadrant = i * 256f..(i + 1) * 256f
                assertThat(placed.points.all { it.x in quadrant && it.y in quadrant }).isTrue()
                // The input hillside drops 12 m per row. Its sample centers lie half a cell in.
                val row = (1200 - placed.text.toInt()) / 12f
                val y = (row - margin + 0.5f) * 512f / side
                for (point in placed.points) assertThat(point.y).isWithin(0.01f).of(y)
            }
        }
    }
}
