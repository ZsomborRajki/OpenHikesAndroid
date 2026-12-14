package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareMapPosterTest {
    @Test
    fun theTrailIsFittedClearOfTheFiguresAndTheWordmarkOnEveryShape() {
        for (format in WalkShareFormat.entries) {
            val size = WalkShareSize(width = 1080.0, height = format.pixelHeight.toDouble())
            val frame = WalkShareMapPoster.trailFrame(size)
            val square = WalkShareMapPoster.trailSquare(size)

            assertThat(frame.minY).isWithin(1e-9).of(size.height * WalkShareMapPoster.TRAIL_TOP)
            assertThat(frame.maxY).isWithin(1e-9).of(size.height * (1.0 - WalkShareMapPoster.TRAIL_BOTTOM))
            assertThat(frame.minX).isWithin(1e-9).of(size.width * WalkShareMapPoster.TRAIL_SIDE)
            assertThat(square.width).isEqualTo(square.height)
            assertThat(square.minX).isAtLeast(frame.minX - 1e-9)
            assertThat(square.maxX).isAtMost(frame.maxX + 1e-9)
            assertThat(square.minY).isAtLeast(frame.minY - 1e-9)
            assertThat(square.maxY).isAtMost(frame.maxY + 1e-9)
            assertThat(square.midX).isWithin(1e-9).of(frame.midX)
            assertThat(square.midY).isWithin(1e-9).of(frame.midY)
        }
    }

    @Test
    fun aTrailFillsTheFrameAlongItsTighterSide() {
        val story = WalkShareSize(width = 1080.0, height = 1920.0)
        val frame = WalkShareMapPoster.trailFrame(story)

        val placed = WalkShareMapPoster.placed(
            listOf(listOf(WalkSharePoint(0.0, 0.5), WalkSharePoint(1.0, 0.5))),
            story
        )

        assertThat(placed.single().first().x).isWithin(1e-9).of(frame.minX)
        assertThat(placed.single().last().x).isWithin(1e-9).of(frame.maxX)
        assertThat(placed.single().first().y).isWithin(1e-9).of(frame.midY)
    }

    @Test
    fun eachWalkedRunIsPlacedOnItsOwnSoNothingIsDrawnAcrossAPause() {
        val runs = listOf(
            listOf(WalkSharePoint(0.0, 0.0), WalkSharePoint(0.0, 1.0)),
            listOf(WalkSharePoint(1.0, 0.0), WalkSharePoint(1.0, 1.0))
        )

        val placed = WalkShareMapPoster.placed(runs, WalkShareSize(1080.0, 1080.0))

        assertThat(placed).hasSize(2)
        assertThat(placed.map { it.size }).containsExactly(2, 2)
    }
}
