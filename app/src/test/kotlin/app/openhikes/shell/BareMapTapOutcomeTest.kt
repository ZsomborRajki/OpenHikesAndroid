package app.openhikes.shell

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BareMapTapOutcomeTest {
    @Test
    fun aRaisedSheetDropsToItsPeekBeforeAnythingHides() {
        assertThat(bareMapTapOutcome(SheetDetent.HALF, isChromeHidden = false))
            .isEqualTo(BareMapTapOutcome.LowerSheet)
        assertThat(bareMapTapOutcome(SheetDetent.EXPANDED, isChromeHidden = false))
            .isEqualTo(BareMapTapOutcome.LowerSheet)
    }

    @Test
    fun withTheSheetDownATapHidesTheChromeAndTheNextOneShowsIt() {
        assertThat(bareMapTapOutcome(SheetDetent.PEEK, isChromeHidden = false))
            .isEqualTo(BareMapTapOutcome.SetChromeHidden(hidden = true))
        assertThat(bareMapTapOutcome(SheetDetent.PEEK, isChromeHidden = true))
            .isEqualTo(BareMapTapOutcome.SetChromeHidden(hidden = false))
    }
}
