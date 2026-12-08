package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class HomeChipTipsTest {
    @Test
    fun trailTipIsDueOnlyForHikersWhoStillWantCreationTips() {
        assertThat(due(FirstRunTip.MAKE_TRAIL, creationTipsAreWanted = true)).isEqualTo(FirstRunTip.MAKE_TRAIL)
        assertThat(due(FirstRunTip.MAKE_TRAIL, creationTipsAreWanted = false)).isNull()
    }

    @Test
    fun communityTipIsDueOnlyWhileTheCommunityChipIsOffered() {
        assertThat(due(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = true))
            .isEqualTo(FirstRunTip.COMMUNITY_TAB)
        assertThat(due(FirstRunTip.COMMUNITY_TAB, isCommunityChipOffered = false)).isNull()
        assertThat(due(FirstRunTip.COMMUNITY_TAB, creationTipsAreWanted = false, isCommunityChipOffered = true))
            .isEqualTo(FirstRunTip.COMMUNITY_TAB)
    }

    @Test
    fun tipsThatExplainOtherControlsAreNeverShownUnderTheChips() {
        val otherTips = FirstRunTip.entries - setOf(FirstRunTip.MAKE_TRAIL, FirstRunTip.COMMUNITY_TAB)
        (otherTips + null).forEach { tip ->
            assertThat(due(tip, isCommunityChipOffered = true)).isNull()
        }
    }

    @Test
    fun tipMovesIntoTheSheetInTheSidePanelAndWhileTheCompactSheetCoversTheMap() {
        assertThat(HomeChipTips.showsInSheet(chipsDockInSidePanel = true, isSheetCoveringMap = false)).isTrue()
        assertThat(HomeChipTips.showsInSheet(chipsDockInSidePanel = false, isSheetCoveringMap = true)).isTrue()
        assertThat(HomeChipTips.showsInSheet(chipsDockInSidePanel = false, isSheetCoveringMap = false)).isFalse()
    }

    @Test
    fun aDueChipTipHasExactlyOneHomeAtEverySheetHeight() {
        // (side panel, sheet covering the map): only the compact sheet can cover the map.
        val layouts = listOf(true to false, false to false, false to true)
        listOf(FirstRunTip.MAKE_TRAIL, FirstRunTip.COMMUNITY_TAB).forEach { tip ->
            layouts.forEach { (sidePanel, sheetCoversMap) ->
                val overMap = MapTipPlacement.resolve(
                    dueMainTip = tip,
                    creationTipsAreWanted = true,
                    isOnRoot = true,
                    isRecordButtonOffered = true,
                    areaSearchIsIdle = false,
                    isSheetCoveringMap = sheetCoversMap,
                    areHomeChipsOverMap = !sidePanel,
                    isCommunityChipOffered = true
                ) == MapTipPlacement.UnderHomeChips(tip)
                val inSheet = HomeChipTips.showsInSheet(sidePanel, sheetCoversMap)
                assertWithMessage("$tip, side panel $sidePanel, sheet covers map $sheetCoversMap")
                    .that(overMap xor inSheet)
                    .isTrue()
            }
        }
    }

    private fun due(
        tip: FirstRunTip?,
        creationTipsAreWanted: Boolean = true,
        isCommunityChipOffered: Boolean = false
    ): FirstRunTip? = HomeChipTips.dueTip(tip, creationTipsAreWanted, isCommunityChipOffered)
}
