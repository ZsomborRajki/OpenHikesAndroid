package app.openhikes.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesDarkColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesLightColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesMapChromeTheme
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.designsystem.theme.mapControlBorder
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
        lateinit var light: ColorScheme
        lateinit var dark: ColorScheme
        composeRule.setContent {
            OpenHikesTheme(darkTheme = false, dynamicColor = false) {
                light = MaterialTheme.colorScheme
                OpenHikesMapChromeTheme(darkTheme = true) {
                    dark = MaterialTheme.colorScheme
                }
            }
        }

        assertThat(light.mapControlSurface).isEqualTo(Color.White)
        assertThat(light.mapSheetSurface).isEqualTo(Color.White)
        assertThat(light.mapControlBorder).isNull()
        assertThat(dark.mapControlSurface).isEqualTo(OpenHikesDarkColorScheme.surfaceBright)
        assertThat(dark.mapSheetSurface).isEqualTo(OpenHikesDarkColorScheme.surface)
        assertThat(dark.mapControlBorder).isEqualTo(BorderStroke(1.dp, OpenHikesDarkColorScheme.surface))
    }
}
