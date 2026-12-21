package app.openhikes.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.openhikes.core.designsystem.theme.OpenHikesDarkColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesLightColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesMapChromeTheme
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.designsystem.theme.mapSheetSurface
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenHikesThemeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lightThemeAppliesFallbackPalette() {
        var resolvedPrimary = Color.Unspecified
        composeRule.setContent {
            OpenHikesTheme(darkTheme = false, dynamicColor = false) {
                resolvedPrimary = MaterialTheme.colorScheme.primary
                Text(text = "Light Trail")
            }
        }

        composeRule.onNodeWithText("Light Trail").assertIsDisplayed()
        assertThat(resolvedPrimary).isEqualTo(OpenHikesLightColorScheme.primary)
    }

    @Test
    fun darkThemeAppliesFallbackPalette() {
        var resolvedPrimary = Color.Unspecified
        composeRule.setContent {
            OpenHikesTheme(darkTheme = true, dynamicColor = false) {
                resolvedPrimary = MaterialTheme.colorScheme.primary
                Text(text = "Dark Trail")
            }
        }

        composeRule.onNodeWithText("Dark Trail").assertIsDisplayed()
        assertThat(resolvedPrimary).isEqualTo(OpenHikesDarkColorScheme.primary)
    }

    @Test
    fun mapControlsFollowTheMapAppearanceIndependentlyOfTheSheet() {
        var lightControls = Color.Unspecified
        var lightSheet = Color.Unspecified
        var darkControls = Color.Unspecified
        composeRule.setContent {
            OpenHikesTheme(darkTheme = false, dynamicColor = false) {
                lightControls = MaterialTheme.colorScheme.mapControlSurface
                lightSheet = MaterialTheme.colorScheme.mapSheetSurface
                OpenHikesMapChromeTheme(darkTheme = true) {
                    darkControls = MaterialTheme.colorScheme.mapControlSurface
                }
            }
        }

        assertThat(lightControls).isEqualTo(Color.White)
        assertThat(lightSheet).isEqualTo(Color.White)
        assertThat(darkControls).isEqualTo(OpenHikesDarkColorScheme.surfaceContainerHigh)
    }
}
