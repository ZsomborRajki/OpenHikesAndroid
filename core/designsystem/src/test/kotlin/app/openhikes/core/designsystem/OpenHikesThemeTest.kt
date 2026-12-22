package app.openhikes.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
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
import com.google.common.truth.Truth.assertWithMessage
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

    /** The dark values are the ones Google Maps draws its filled and tonal buttons in. */
    @Test
    fun darkButtonsTakeGoogleMapsColors() {
        assertThat(OpenHikesDarkColorScheme.primary).isEqualTo(Color(0xFF58B9CA))
        assertThat(OpenHikesDarkColorScheme.onPrimary).isEqualTo(Color(0xFF002025))
        assertThat(OpenHikesDarkColorScheme.secondaryContainer).isEqualTo(Color(0xFF00363E))
        assertThat(OpenHikesDarkColorScheme.onSecondaryContainer).isEqualTo(Color(0xFF9FEFFF))
    }

    @Test
    fun everyAccentLabelStaysLegibleOnItsFill() {
        for (scheme in listOf(OpenHikesLightColorScheme, OpenHikesDarkColorScheme)) {
            for ((label, fill) in accentPairs(scheme)) {
                assertWithMessage("$label on $fill").that(contrast(label, fill)).isAtLeast(WCAG_AA_TEXT_CONTRAST)
            }
        }
    }

    @Test
    fun wallpaperColorsTintTheSurfacesAndLeaveTheAccentsAlone() {
        lateinit var light: ColorScheme
        lateinit var dark: ColorScheme
        lateinit var wallpaperDark: ColorScheme
        composeRule.setContent {
            wallpaperDark = dynamicDarkColorScheme(LocalContext.current)
            OpenHikesTheme(darkTheme = false) {
                light = MaterialTheme.colorScheme
                OpenHikesMapChromeTheme(darkTheme = true) {
                    dark = MaterialTheme.colorScheme
                }
            }
        }

        assertThat(accentPairs(light)).isEqualTo(accentPairs(OpenHikesLightColorScheme))
        assertThat(accentPairs(dark)).isEqualTo(accentPairs(OpenHikesDarkColorScheme))
        assertThat(dark.surface).isEqualTo(wallpaperDark.surface)
        assertThat(dark.surface).isNotEqualTo(OpenHikesDarkColorScheme.surface)
        assertThat(dark.tertiary).isEqualTo(wallpaperDark.tertiary)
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

    private fun accentPairs(scheme: ColorScheme): List<Pair<Color, Color>> = listOf(
        scheme.onPrimary to scheme.primary,
        scheme.onPrimaryContainer to scheme.primaryContainer,
        scheme.onSecondary to scheme.secondary,
        scheme.onSecondaryContainer to scheme.secondaryContainer
    )

    private fun contrast(first: Color, second: Color): Float {
        val lighter = maxOf(first.luminance(), second.luminance())
        val darker = minOf(first.luminance(), second.luminance())
        return (lighter + LUMINANCE_OFFSET) / (darker + LUMINANCE_OFFSET)
    }

    private companion object {
        const val WCAG_AA_TEXT_CONTRAST = 4.5f
        const val LUMINANCE_OFFSET = 0.05f
    }
}
