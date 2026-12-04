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
    fun figureFormattingAndSelectPlacementRespectZoomMarkingAndDirection() {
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
        val markedTile = TileAddress(z = 14, x = 8780, y = 5714) // even sum -> marked
        val unmarkedTile = TileAddress(z = 14, x = 8781, y = 5714) // odd sum -> unmarked
        val lowZoomTile = TileAddress(z = 12, x = 2194, y = 1428)

        val heights = ReliefHeights(
            tile = markedTile,
            side = side,
            margin = margin,
            heights = values,
            broad = values.copyOf(),
            metersPerSample = FloatArray(width) { 10f }
        )
        val interval = checkNotNull(ReliefContours.Look.LIGHT.interval(14, ReliefContours.Unit.METERS))
        val runs = ReliefContours.lines(heights, interval.everyMeters, interval.indexEvery)

        assertThat(
            ReliefContourFigures.selectPlacement(lowZoomTile, heights, runs, ReliefContours.Unit.METERS, 512f, 48f)
        ).isNull()
        assertThat(
            ReliefContourFigures.selectPlacement(unmarkedTile, heights, runs, ReliefContours.Unit.METERS, 512f, 48f)
        ).isNull()

        val placed = checkNotNull(
            ReliefContourFigures.selectPlacement(markedTile, heights, runs, ReliefContours.Unit.METERS, 512f, 48f)
        )
        assertThat(placed.isIndex).isTrue()
        assertThat(placed.text.toInt() % 100).isEqualTo(0)
        // Oriented left-to-right for readable text rendering.
        assertThat(placed.points.last().x).isGreaterThan(placed.points.first().x)
    }
}
