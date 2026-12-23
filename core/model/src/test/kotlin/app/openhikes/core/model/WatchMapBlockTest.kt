package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class WatchMapBlockTest {
    private val left = TileAddress(16, 34_312, 23_036)

    @Test
    fun squaresAreDrawnTogetherWithTheirNeighborsInOneCell() {
        val row = (0 until 6).map { TileAddress(16, left.x + it, left.y) }

        val blocks = WatchMapBlock.of(row + TileAddress(12, 2_144, 1_439))

        assertThat(blocks.map { it.squares.size }).containsExactly(4, 2, 1).inOrder()
        assertThat(blocks.all { it.isConsistent }).isTrue()
        assertThat(blocks.flatMap { it.squares }).containsExactlyElementsIn(row + TileAddress(12, 2_144, 1_439))
    }

    /** The middle of each square's picture is the middle of that square's ground. */
    @Test
    fun eachPictureIsCutWhereItsGroundIsDrawn() {
        val block = WatchMapBlock(listOf(left, TileAddress(16, left.x + 2, left.y + 1)))
        val view = block.view()

        assertThat(view.zoom).isWithin(1e-9).of(15.0)
        assertThat(block.pixelWidth / view.card.width).isWithin(1e-9).of(1.5)
        assertThat(block.pixelHeight / view.card.height).isWithin(1e-9).of(1.5)
        for (square in block.squares) {
            val (x, y) = block.offsetOf(square)
            val middle = view.project(square.centerCoordinate())
            assertWithMessage("$square across").that(middle.x * 1.5).isWithin(0.5).of(x + 192.0)
            // A square's middle latitude is a hair off the middle of its picture.
            assertWithMessage("$square down").that(middle.y * 1.5).isWithin(1.0).of(y + 192.0)
            assertThat(x + WatchTrailMap.PICTURE_PIXELS).isAtMost(block.pixelWidth)
            assertThat(y + WatchTrailMap.PICTURE_PIXELS).isAtMost(block.pixelHeight)
        }
    }

    @Test
    fun anythingButNeighborsOfOneCellIsNoBlock() {
        val farApart = listOf(left, TileAddress(16, left.x + 4, left.y))
        val twoZooms = listOf(left, TileAddress(15, left.x / 2, left.y / 2))
        val tooFine = listOf(TileAddress(17, left.x * 2, left.y * 2))
        val offTheMap = listOf(TileAddress(2, 4, 0))

        for (squares in listOf(emptyList(), farApart, twoZooms, tooFine, offTheMap, listOf(left, left))) {
            assertWithMessage("$squares").that(WatchMapBlock(squares).isConsistent).isFalse()
        }
    }
}
