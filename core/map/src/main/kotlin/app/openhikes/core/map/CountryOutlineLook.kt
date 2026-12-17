package app.openhikes.core.map

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import app.openhikes.core.designsystem.theme.OpenHikesDarkColorScheme
import app.openhikes.core.designsystem.theme.OpenHikesLightColorScheme
import app.openhikes.core.designsystem.theme.rememberMapChromeColorScheme
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog

/*
 * The Offline Maps country outlines are colored for the map they are drawn over, not for the phone.
 *
 * They used to take the phone theme's primary, so a dark phone over the light OpenHikes map drew a
 * chosen country in the dark theme's pale green (#8BD5A5) over the light map's forest (#ADD19E): a
 * contrast of about 1.02 to 1, gone in the woods. Now the map's appearance (its style's chrome, as
 * the floating controls use) picks the scheme, the phone's dynamic color is kept when it stays
 * legible over that map's ground, and otherwise the pinned OpenHikes palette of the same appearance
 * takes over. Every stroke also sits on a casing in the map's surface color, so it keeps an edge
 * over shaded relief and raster tiles whose colors the palette does not know.
 *
 * The states differ by more than color: a chosen country is drawn twice as wide, a downloaded one
 * is filled, and one only listed is neither.
 */

/** WCAG 2 contrast a non-text graphic needs against what is next to it. */
internal const val COUNTRY_OUTLINE_MIN_CONTRAST = 3.0

internal const val COUNTRY_OUTLINE_PLAIN_STROKE_OPACITY = 0.75f
private const val INSTALLED_FILL_ALPHA = 0.22f
private const val SELECTED_FILL_ALPHA = 0.10f
private const val BASE_STROKE_WIDTH_DP = 1.5f
private const val SELECTED_STROKE_WIDTH_DP = 3.0f
private const val CASING_EXTRA_WIDTH_DP = 2.0f
private const val CASING_OPACITY = 0.6f
private const val LUMINANCE_OFFSET = 0.05

/**
 * What an outline is drawn over: whether the map is light or dark, and the ground colors it draws.
 */
@Immutable
internal data class CountryOutlineBackdrop(val chrome: MapChrome, val ground: List<Color>) {
    companion object {
        val Default: CountryOutlineBackdrop = countryOutlineBackdropFor(MapStyleCatalog.default)
    }
}

/**
 * The backdrop of [style]: an OpenHikes vector style's own palette, and the light OpenStreetMap
 * Carto ground the OpenHikes light palette mirrors for raster and remote styles, which all draw a
 * light page.
 */
internal fun countryOutlineBackdropFor(style: MapStyle): CountryOutlineBackdrop {
    val palette = style.vectorPalette?.let(::openHikesVectorPaletteFor) ?: OpenHikesCartoLightPalette
    return CountryOutlineBackdrop(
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
 * Colors of the outlines: [accent] for downloaded and chosen countries, [plain] for those only
 * listed, and [casing] under every stroke.
 */
@Immutable
internal data class CountryOutlineColors(val accent: Color, val plain: Color, val casing: Color)

/**
 * Picks the outline colors for a map of [mapIsDark] appearance drawing [ground], starting from
 * [mapScheme], the app's scheme turned to the map's appearance (dynamic color when the phone uses
 * it). A color of [mapScheme] is kept when it reaches [COUNTRY_OUTLINE_MIN_CONTRAST] over every
 * ground color; otherwise the pinned OpenHikes palette of the same appearance is used.
 */
internal fun resolveCountryOutlineColors(
    mapScheme: ColorScheme,
    mapIsDark: Boolean,
    ground: List<Color>
): CountryOutlineColors {
    val pinned = if (mapIsDark) OpenHikesDarkColorScheme else OpenHikesLightColorScheme
    return CountryOutlineColors(
        accent = mostLegible(listOf(mapScheme.primary, pinned.primary), ground, opacity = 1f),
        plain = mostLegible(
            listOf(mapScheme.onSurfaceVariant, pinned.onSurfaceVariant, pinned.onSurface),
            ground,
            opacity = COUNTRY_OUTLINE_PLAIN_STROKE_OPACITY
        ),
        casing = mapScheme.surface
    )
}

/**
 * The outline colors for the map drawn now. They follow a change of map style, of the phone's
 * theme, or of its dynamic color, without touching the outlines' geometry.
 */
@Composable
internal fun rememberCountryOutlineColors(backdrop: CountryOutlineBackdrop): CountryOutlineColors {
    val mapIsDark = backdrop.chrome.resolveDarkTheme(isSystemInDarkTheme())
    val mapScheme = rememberMapChromeColorScheme(darkTheme = mapIsDark)
    return remember(mapScheme, mapIsDark, backdrop) {
        resolveCountryOutlineColors(mapScheme, mapIsDark, backdrop.ground)
    }
}

/** How one outline state is drawn, layer by layer, under stable layer ids. */
@Immutable
internal data class CountryOutlineStyle(
    val idPrefix: String,
    val fillColor: Color?,
    val fillOpacity: Float,
    val strokeColor: Color,
    val strokeOpacity: Float,
    val strokeWidthDp: Float,
    val casingColor: Color,
    val casingOpacity: Float,
    val casingWidthDp: Float
)

internal enum class CountryOutlineState(val idPrefix: String) {
    AVAILABLE("offline-outline-base"),
    INSTALLED("offline-outline-installed"),
    SELECTED("offline-outline-selected"),
    SELECTED_INSTALLED("offline-outline-selected-installed");

    companion object {
        fun of(outline: MapCountryOutline): CountryOutlineState = when {
            outline.isSelected && outline.isInstalled -> SELECTED_INSTALLED
            outline.isSelected -> SELECTED
            outline.isInstalled -> INSTALLED
            else -> AVAILABLE
        }
    }
}

internal fun countryOutlineStyle(state: CountryOutlineState, colors: CountryOutlineColors): CountryOutlineStyle {
    val isSelected = state == CountryOutlineState.SELECTED || state == CountryOutlineState.SELECTED_INSTALLED
    val strokeWidth = if (isSelected) SELECTED_STROKE_WIDTH_DP else BASE_STROKE_WIDTH_DP
    val fillOpacity = when (state) {
        CountryOutlineState.AVAILABLE -> 0f
        CountryOutlineState.SELECTED -> SELECTED_FILL_ALPHA
        CountryOutlineState.INSTALLED, CountryOutlineState.SELECTED_INSTALLED -> INSTALLED_FILL_ALPHA
    }
    val isPlain = state == CountryOutlineState.AVAILABLE
    return CountryOutlineStyle(
        idPrefix = state.idPrefix,
        fillColor = if (isPlain) null else colors.accent,
        fillOpacity = fillOpacity,
        strokeColor = if (isPlain) colors.plain else colors.accent,
        strokeOpacity = if (isPlain) COUNTRY_OUTLINE_PLAIN_STROKE_OPACITY else 1f,
        strokeWidthDp = strokeWidth,
        casingColor = colors.casing,
        casingOpacity = CASING_OPACITY,
        casingWidthDp = strokeWidth + CASING_EXTRA_WIDTH_DP
    )
}

/** Contrast of [color] drawn at [opacity] over [ground], as WCAG 2 measures it. */
internal fun strokeContrast(color: Color, opacity: Float, ground: Color): Double {
    val drawn = color.copy(alpha = opacity).compositeOver(ground)
    val lighter = maxOf(drawn.luminance(), ground.luminance())
    val darker = minOf(drawn.luminance(), ground.luminance())
    return (lighter + LUMINANCE_OFFSET) / (darker + LUMINANCE_OFFSET)
}

private fun mostLegible(candidates: List<Color>, ground: List<Color>, opacity: Float): Color {
    fun worst(color: Color): Double = ground.minOf { strokeContrast(color, opacity, it) }
    return candidates.firstOrNull { worst(it) >= COUNTRY_OUTLINE_MIN_CONTRAST }
        ?: candidates.maxBy(::worst)
}
