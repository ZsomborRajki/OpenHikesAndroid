package app.openhikes.shell

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MapCompassTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theNeedleTurnsAgainstTheMapSoItKeepsPointingNorth() {
        assertThat(compassNeedleRotation(0.0)).isZero()
        assertThat(compassNeedleRotation(90.0)).isEqualTo(-90f)
        assertThat(compassNeedleRotation(225.0)).isEqualTo(-225f)
        assertThat(compassNeedleRotation(Double.NaN)).isZero()
        assertThat(compassNeedleRotation(Double.POSITIVE_INFINITY)).isZero()
    }

    @Test
    fun talkBackHearsWhichWayTheTurnedMapFacesAndTheTapTurnsItNorth() {
        val bearing = MutableStateFlow(90.0)
        var resetCount = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapSecondaryToolbar(
                    isMapModesOpen = false,
                    showZoomButtons = false,
                    cameraChrome = MapCameraChromeState(
                        isRotatedFlow = MutableStateFlow(true),
                        bearingFlow = bearing,
                        onResetNorth = { resetCount += 1 }
                    ),
                    onOpenMapModes = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON)
            .assertContentDescriptionEquals("Reset map north")
            .assert(hasStateDescription("Map faces east"))

        bearing.value = 200.0
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON)
            .assert(hasStateDescription("Map faces south"))
            .performClick()

        assertThat(resetCount).isEqualTo(1)
    }

    private fun hasStateDescription(value: String): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)
}
