package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.ui.theme.isDrawnDark

/**
 * What everything the app draws over the map is drawn over: whether the map is light or dark, and
 * the ground colors it paints. The Offline Maps country outlines pick their colors against it
 * (`CountryOutlineLook.kt`), and every line whose outline the app picks takes that outline from it
 * (`MapLineOutline.kt`), so both follow the map drawn rather than the phone's theme.
 */
@Immutable
internal data class MapBackdrop(val chrome: MapChrome, val ground: List<Color>) {
    /** Whether this map is drawn dark now, its chrome read against the phone only where it follows it. */
    @Composable
    @ReadOnlyComposable
    fun isDrawnDark(): Boolean = chrome.isDrawnDark()

    companion object {
        val Default: MapBackdrop = mapBackdropFor(MapStyleCatalog.default)
    }
}

/**
 * The backdrop of [style]: an OpenHikes vector style's own palette, satellite imagery's ground for
 * a style that draws imagery, and for every other raster and remote style, which all draw a light
 * page, the light OpenStreetMap Carto ground the OpenHikes light palette mirrors.
 */
internal fun mapBackdropFor(style: MapStyle): MapBackdrop {
    if (style.drawsImagery) return MapBackdrop(chrome = style.chrome, ground = SatelliteImageryGround)
    val palette = style.vectorPalette?.let(::openHikesVectorPaletteFor) ?: OpenHikesCartoLightPalette
    return MapBackdrop(
        chrome = style.chrome,
        ground = listOf(
            palette.earth,
            palette.forest,
            palette.meadow,
            palette.scrub,
            palette.bareRock,
            palette.glacier,
            palette.farmland,
            palette.landuse,
            palette.residential,
            palette.parks,
            palette.water
        )
    )
}

/**
 * The ground satellite imagery shows a hiker, in representative true colors: conifer and
 * broadleaf forest, meadow, scrub, bare earth, rock and scree, farmland, settlement, and open
 * water. They are typical values for those covers, not measured from a provider's tiles.
 *
 * Imagery is dark at every hour, which is why an imagery style's chrome is dark: over these colors
 * the white outline a map drawn dark gives its lines (`MapLineOutline.kt`) stands at 5.5 to 14.8
 * to 1, where black, the light-map outline, falls to 1.4 to 1 over forest and water. The Offline
 * Maps country outlines pick their colors against them too (`CountryOutlineLook.kt`).
 *
 * Snow, glacier and sand are left out on purpose: the dark map's pale strokes are picked to read
 * over the dark covers that fill most of a hiker's imagery, and fade over those bright ones. There
 * a line still shows its own tint inside its white outline, and a country outline keeps its edge
 * through the dark casing it is drawn on.
 */
internal val SatelliteImageryGround: List<Color> = listOf(
    Color(0xFF1E2B1E),
    Color(0xFF2E3D24),
    Color(0xFF4F5B33),
    Color(0xFF4A4A34),
    Color(0xFF5E5040),
    Color(0xFF6B6760),
    Color(0xFF6A6A48),
    Color(0xFF615E59),
    Color(0xFF1B2A35)
)
