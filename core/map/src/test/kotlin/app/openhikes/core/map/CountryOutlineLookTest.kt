package app.openhikes.core.map

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import app.openhikes.core.designsystem.theme.OpenHikesDarkColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesLightColorScheme
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.ProEntitlement
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class CountryOutlineLookTest {
    @Test
    fun lightMapOnDarkPhoneTakesTheLightPaletteNotThePhonesPaleGreen() {
        val backdrop = mapBackdropFor(MapStyleCatalog.openHikes)
        val forest = OpenHikesCartoLightPalette.forest

        // The issue's case: the dark theme's primary over the light map's forest.
        assertThat(strokeContrast(OpenHikesDarkColorScheme.primary, 1f, forest)).isLessThan(1.1)

        val colors = resolveCountryOutlineColors(OpenHikesLightColorScheme, mapIsDark = false, ground = backdrop.ground)
        assertThat(colors.accent).isEqualTo(OpenHikesLightColorScheme.primary)
        assertThat(strokeContrast(colors.accent, 1f, forest)).isAtLeast(COUNTRY_OUTLINE_MIN_CONTRAST)
    }

    @Test
    fun everyCatalogStyleOutlinesEveryStateLegiblyOverItsGroundWhicheverThemeThePhoneUses() {
        for (style in MapStyleCatalog.all) {
            val backdrop = mapBackdropFor(style)
            val outlinesByPhone = listOf(false, true).map { phoneIsDark ->
                val mapIsDark = backdrop.chrome.resolveDarkTheme(systemDarkTheme = phoneIsDark)
                val pinned = if (mapIsDark) OpenHikesDarkColorScheme else OpenHikesLightColorScheme
                val colors = resolveCountryOutlineColors(pinned, mapIsDark, backdrop.ground)
                for (state in CountryOutlineState.entries) {
                    val look = countryOutlineStyle(state, colors)
                    for (ground in backdrop.ground) {
                        assertWithMessage("${style.id} $state over $ground, phone dark=$phoneIsDark")
                            .that(strokeContrast(look.strokeColor, look.strokeOpacity, ground))
                            .isAtLeast(COUNTRY_OUTLINE_MIN_CONTRAST)
                    }
                }
                colors
            }
            assertWithMessage("${style.id} outlines follow the map, not the phone")
                .that(outlinesByPhone[0])
                .isEqualTo(outlinesByPhone[1])
        }
    }

    @Test
    fun darkMapsTakeTheDarkPaletteAndLightMapsTheLight() {
        for (style in MapStyleCatalog.all) {
            val backdrop = mapBackdropFor(style)
            val mapIsDark = backdrop.chrome == MapChrome.DARK
            val pinned = if (mapIsDark) OpenHikesDarkColorScheme else OpenHikesLightColorScheme
            val colors = resolveCountryOutlineColors(pinned, mapIsDark, backdrop.ground)
            assertWithMessage(style.id).that(colors.accent).isEqualTo(pinned.primary)
            assertWithMessage(style.id).that(colors.casing).isEqualTo(pinned.surface)
        }
        assertThat(mapBackdropFor(MapStyleCatalog.openHikesDark).chrome).isEqualTo(MapChrome.DARK)
        assertThat(mapBackdropFor(MapStyleCatalog.openHikesTerrainDark).chrome).isEqualTo(MapChrome.DARK)
    }

    @Test
    fun dynamicColorIsKeptWhereItStaysLegibleAndReplacedWhereItDoesNot() {
        val ground = mapBackdropFor(MapStyleCatalog.openHikes).ground
        val legible = lightColorScheme(primary = Color(0xFF2A4F8F), onSurfaceVariant = Color(0xFF44474E))
        val kept = resolveCountryOutlineColors(legible, mapIsDark = false, ground = ground)
        assertThat(kept.accent).isEqualTo(legible.primary)
        assertThat(kept.plain).isEqualTo(legible.onSurfaceVariant)
        assertThat(kept.casing).isEqualTo(legible.surface)

        val faint = lightColorScheme(primary = Color(0xFF9CCB8A), onSurfaceVariant = Color(0xFFB0B8A8))
        val replaced = resolveCountryOutlineColors(faint, mapIsDark = false, ground = ground)
        assertThat(replaced.accent).isEqualTo(OpenHikesLightColorScheme.primary)
        assertThat(replaced.plain).isEqualTo(OpenHikesLightColorScheme.onSurfaceVariant)

        val darkGround = mapBackdropFor(MapStyleCatalog.openHikesDark).ground
        val dimDark = darkColorScheme(primary = Color(0xFF3B5A45))
        assertThat(resolveCountryOutlineColors(dimDark, mapIsDark = true, ground = darkGround).accent)
            .isEqualTo(OpenHikesDarkColorScheme.primary)
    }

    @Test
    fun aKeyGatedStyleWithoutItsKeyOutlinesForTheMapDrawnInItsPlace() {
        val plan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.STADIA_OUTDOORS),
            allowRemoteRequests = true,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED,
            mapProviderKeys = MapProviderKeys.Empty
        )
        assertThat(plan.backdrop).isEqualTo(mapBackdropFor(MapStyleCatalog.default))

        val darkPlan = resolveMapStylePlan(
            overlayState = MapOverlayState(mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK),
            allowRemoteRequests = false,
            loadedRemoteStyleIds = emptySet(),
            entitlement = ProEntitlement.ENTITLED
        )
        assertThat(darkPlan.backdrop.chrome).isEqualTo(MapChrome.DARK)
        assertThat(darkPlan.backdrop.ground).contains(OpenHikesDarkPalette.forest)
    }

    @Test
    fun statesDifferByWidthOrFillNotOnlyByColor() {
        val colors = resolveCountryOutlineColors(
            OpenHikesLightColorScheme,
            mapIsDark = false,
            ground = mapBackdropFor(MapStyleCatalog.openHikes).ground
        )
        val looks = CountryOutlineState.entries.associateWith { countryOutlineStyle(it, colors) }
        val shapes = looks.values.map { it.strokeWidthDp to it.fillOpacity }
        assertThat(shapes).containsNoDuplicates()

        val available = looks.getValue(CountryOutlineState.AVAILABLE)
        val installed = looks.getValue(CountryOutlineState.INSTALLED)
        val selected = looks.getValue(CountryOutlineState.SELECTED)
        assertThat(available.fillColor).isNull()
        assertThat(installed.fillOpacity).isGreaterThan(0f)
        assertThat(selected.strokeWidthDp).isGreaterThan(installed.strokeWidthDp)
        for (look in looks.values) {
            assertThat(look.casingWidthDp).isGreaterThan(look.strokeWidthDp)
        }
        assertThat(looks.values.map { it.idPrefix }).containsExactly(
            "offline-outline-base",
            "offline-outline-installed",
            "offline-outline-selected",
            "offline-outline-selected-installed"
        ).inOrder()
    }

    @Test
    fun eachOutlineFallsInTheBucketOfItsState() {
        fun outline(installed: Boolean, selected: Boolean) = MapCountryOutline("AT", emptyList(), installed, selected)
        val expected = mapOf(
            outline(installed = false, selected = false) to CountryOutlineState.AVAILABLE,
            outline(installed = true, selected = false) to CountryOutlineState.INSTALLED,
            outline(installed = false, selected = true) to CountryOutlineState.SELECTED,
            outline(installed = true, selected = true) to CountryOutlineState.SELECTED_INSTALLED
        )
        for ((outline, state) in expected) {
            assertThat(CountryOutlineState.of(outline)).isEqualTo(state)
        }
    }
}
