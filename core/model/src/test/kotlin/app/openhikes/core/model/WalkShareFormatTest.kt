package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WalkShareFormatTest {
    @Test
    fun eachShapeIsExported1080PixelsWideAtItsOwnHeight() {
        assertThat(WalkShareFormat.PIXEL_WIDTH).isEqualTo(1080)
        assertThat(WalkShareFormat.STORY.pixelHeight).isEqualTo(1920)
        assertThat(WalkShareFormat.PORTRAIT.pixelHeight).isEqualTo(1350)
        assertThat(WalkShareFormat.SQUARE.pixelHeight).isEqualTo(1080)
    }

    @Test
    fun theCardIsTheLargestOfItsShapeTheRoomHolds() {
        val tall = WalkShareSize(width = 370.0, height = 700.0)
        val wide = WalkShareSize(width = 800.0, height = 300.0)

        for (format in WalkShareFormat.entries) {
            for (room in listOf(tall, wide)) {
                val card = format.cardSize(room)
                assertThat(card.width / card.height).isWithin(1e-9).of(format.aspect)
                assertThat(card.width).isAtMost(room.width + 1e-9)
                assertThat(card.height).isAtMost(room.height + 1e-9)
                val touchesWidth = kotlin.math.abs(card.width - room.width) < 1e-9
                val touchesHeight = kotlin.math.abs(card.height - room.height) < 1e-9
                assertThat(touchesWidth || touchesHeight).isTrue()
            }
        }
    }

    @Test
    fun aRoomWithNoSizeYetHoldsNoCard() {
        assertThat(WalkShareFormat.STORY.cardSize(WalkShareSize.Zero)).isEqualTo(WalkShareSize.Zero)
        assertThat(WalkShareFormat.SQUARE.cardSize(WalkShareSize(width = 300.0, height = 0.0)))
            .isEqualTo(WalkShareSize.Zero)
    }

    @Test
    fun thePickerOffersEveryShapeOnceTheStoryFirst() {
        assertThat(WalkShareFormat.pickerOrder.first()).isEqualTo(WalkShareFormat.STORY)
        assertThat(WalkShareFormat.pickerOrder).containsExactlyElementsIn(WalkShareFormat.entries)
        assertThat(WalkShareFormat.entries.map { it.ratio }.toSet()).hasSize(WalkShareFormat.entries.size)
    }
}
