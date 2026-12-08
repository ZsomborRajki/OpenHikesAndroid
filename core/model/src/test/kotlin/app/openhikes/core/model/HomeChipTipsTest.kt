package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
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

    private fun due(
        tip: FirstRunTip?,
        creationTipsAreWanted: Boolean = true,
        isCommunityChipOffered: Boolean = false
    ): FirstRunTip? = HomeChipTips.dueTip(tip, creationTipsAreWanted, isCommunityChipOffered)
}
