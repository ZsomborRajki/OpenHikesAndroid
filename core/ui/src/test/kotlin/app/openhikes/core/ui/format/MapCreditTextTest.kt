package app.openhikes.core.ui.format

import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.MapAttribution
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapCreditTextTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun englishCreditsReadAsTheModelWordsThem() {
        val attribution = MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true)
        var spoken = ""
        composeRule.setContent { spoken = attribution.creditsText() }
        composeRule.waitForIdle()

        assertThat(spoken).isEqualTo(attribution.plainText)
    }

    @Test
    @Config(qualifiers = "de")
    fun theAppsOwnLayerWordsAreTranslatedAndTheProvidersWordingIsNot() {
        val attribution = MapAttribution.forOpenHikes(showsHikingRoutes = true)
        var spoken = ""
        composeRule.setContent { spoken = attribution.creditsText() }
        composeRule.waitForIdle()

        assertThat(spoken).isEqualTo(
            "Data © OpenStreetMap contributors, Landbedeckung © ESA WorldCover, Wanderrouten © Waymarked Trails"
        )
    }
}
