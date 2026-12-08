package app.openhikes.shell

import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SheetCameraInsetsTest {
    @Test
    fun peekingSheetIsLeftOutOfTheViewportWithNoExtraRoom() {
        val insets = sheetCameraInsets(
            sheetDetent = SheetDetent.PEEK,
            isCenterPlacementActive = false,
            peekBottom = PEEK,
            halfBottom = HALF
        )

        assertThat(insets).isEqualTo(SheetCameraInsets(viewportBottom = PEEK, focusBottom = 0.dp))
    }

    @Test
    fun raisedSheetKeepsTheViewportAtPeekAndAsksMovesToKeepTheRestClear() {
        listOf(SheetDetent.HALF, SheetDetent.EXPANDED).forEach { detent ->
            val insets = sheetCameraInsets(
                sheetDetent = detent,
                isCenterPlacementActive = false,
                peekBottom = PEEK,
                halfBottom = HALF
            )

            assertThat(insets.viewportBottom).isEqualTo(PEEK)
            assertThat(insets.focusBottom).isEqualTo(HALF - PEEK)
        }
    }

    @Test
    fun placingAPlaceStopsTheViewportAtTheHalfSheetSoItsCenterPinStaysVisible() {
        val insets = sheetCameraInsets(
            sheetDetent = SheetDetent.HALF,
            isCenterPlacementActive = true,
            peekBottom = PEEK,
            halfBottom = HALF
        )

        assertThat(insets).isEqualTo(SheetCameraInsets(viewportBottom = HALF, focusBottom = 0.dp))
    }

    @Test
    fun aHalfSheetShorterThanThePeekOnAShortWindowNeverAsksForNegativeRoom() {
        val insets = sheetCameraInsets(
            sheetDetent = SheetDetent.HALF,
            isCenterPlacementActive = false,
            peekBottom = PEEK,
            halfBottom = 90.dp
        )

        assertThat(insets).isEqualTo(SheetCameraInsets(viewportBottom = PEEK, focusBottom = 0.dp))
    }

    private companion object {
        val PEEK = 136.dp
        val HALF = 463.dp
    }
}
