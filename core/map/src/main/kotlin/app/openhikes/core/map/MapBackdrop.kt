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
 * the ground colors it paints, with what it shows where it has no map. The Offline Maps country
 * outlines pick their colors against it (`CountryOutlineLook.kt`), and every line whose outline the
 * app picks takes that outline from it (`MapLineOutline.kt`), so both follow the map drawn rather
 * than the phone's theme.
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
 * The backdrop of [style]: an OpenHikes vector style's own palette, and the light OpenStreetMap
 * Carto ground the OpenHikes light palette mirrors for raster and remote styles, which all draw a
 * light page.
 */
internal fun mapBackdropFor(style: MapStyle): MapBackdrop {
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
            palette.empty,
            palette.water
        )
    )
}
