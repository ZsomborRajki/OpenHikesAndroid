package app.openhikes.core.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.designsystem.theme.OpenHikesDarkColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesLightColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapStyleCatalog
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The outline colors as the map composes them, under the app theme the map sits in: they follow the
 * map drawn, matched or mismatched with the phone, and turn over while Offline Maps stays open.
 */
@RunWith(RobolectricTestRunner::class)
class CountryOutlineColorsTest {
    /** The button teal is too pale over the light map's woods, so its darker neighbor is drawn there. */
    private val lightMapAccent = OpenHikesLightColorScheme.onSecondaryContainer

    @get:Rule
    val composeRule = createComposeRule()

    private val lightMap = mapBackdropFor(MapStyleCatalog.openHikes)
    private val darkMap = mapBackdropFor(MapStyleCatalog.openHikesDark)

    @Test
    fun outlinesFollowTheMapWhetherItMatchesThePhoneOrNot() {
        val cases = listOf(
            Triple(lightMap, false, OpenHikesLightColorScheme),
            Triple(lightMap, true, OpenHikesLightColorScheme),
            Triple(darkMap, false, OpenHikesDarkColorScheme),
            Triple(darkMap, true, OpenHikesDarkColorScheme)
        )
        var phoneIsDark by mutableStateOf(false)
        var backdrop by mutableStateOf(lightMap)
        var drawn: CountryOutlineColors? = null
        composeRule.setContent {
            OpenHikesTheme(darkTheme = phoneIsDark, dynamicColor = false) {
                drawn = rememberCountryOutlineColors(backdrop)
            }
        }
        for ((map, phone, expected) in cases) {
            backdrop = map
            phoneIsDark = phone
            composeRule.waitForIdle()
            val colors = checkNotNull(drawn)
            assertThat(colors.accent)
                .isEqualTo(if (expected == OpenHikesLightColorScheme) lightMapAccent else expected.primary)
            assertThat(colors.plain).isEqualTo(expected.onSurfaceVariant)
            assertThat(colors.casing).isEqualTo(expected.surface)
        }
    }

    @Test
    fun aStyleOrThemeChangeWhileOpenRecolorsTheOutlinesAlreadyDrawn() {
        var phoneIsDark by mutableStateOf(true)
        var backdrop by mutableStateOf(lightMap)
        var drawn: CountryOutlineColors? = null
        composeRule.setContent {
            OpenHikesTheme(darkTheme = phoneIsDark, dynamicColor = false) {
                drawn = rememberCountryOutlineColors(backdrop)
            }
        }
        assertThat(checkNotNull(drawn).accent).isEqualTo(lightMapAccent)

        backdrop = darkMap
        composeRule.waitForIdle()
        assertThat(checkNotNull(drawn).accent).isEqualTo(OpenHikesDarkColorScheme.primary)

        phoneIsDark = false
        composeRule.waitForIdle()
        assertThat(checkNotNull(drawn).accent).isEqualTo(OpenHikesDarkColorScheme.primary)

        // The terrain map's woods are paler, so the button teal itself is legible there.
        backdrop = mapBackdropFor(MapStyleCatalog.openHikesTerrain)
        composeRule.waitForIdle()
        assertThat(checkNotNull(drawn).accent).isEqualTo(OpenHikesLightColorScheme.primary)
    }
}
