package app.openhikes.core.designsystem.theme

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private const val DARK_SURFACE_LUMINANCE_THRESHOLD = 0.5f
private const val DARK_NEUTRAL_FILL_ALPHA = 0.19f
private const val LIGHT_NEUTRAL_FILL_ALPHA = 0.14f

private val ColorScheme.isDark: Boolean
    get() = background.luminance() < DARK_SURFACE_LUMINANCE_THRESHOLD

/**
 * Neutral surfaces over a busy map. In daylight the lightest container and a shadow separate
 * controls from the map without a gray wash. At night, lift the controls above the base surface
 * and give the small buttons a dark edge where shadows would blend into the map. Read the local
 * scheme because a map and the sheet above it can have different appearances.
 */
val ColorScheme.mapControlSurface: Color
    get() = if (isDark) surfaceBright else surfaceContainerLowest

val ColorScheme.mapControlBorder: BorderStroke?
    get() = if (isDark) BorderStroke(1.dp, surface) else null

val ColorScheme.mapSheetSurface: Color
    get() = if (isDark) surface else surfaceContainerLowest

/**
 * The fill of a button quieter than a tonal one, mixed over the [ground] it stands on. On the sheet
 * it is the neutral Google Maps measures in each appearance. The mix is opaque, so it draws the same
 * wherever it is rendered.
 */
fun ColorScheme.neutralFillOn(ground: Color): Color =
    secondary.copy(alpha = if (isDark) DARK_NEUTRAL_FILL_ALPHA else LIGHT_NEUTRAL_FILL_ALPHA).compositeOver(ground)

/**
 * Top-level OpenHikes Material 3 Expressive theme: surfaces from the wallpaper's dynamic color or a
 * high-contrast outdoor fallback palette, and the same teal accents and light cards over both.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OpenHikesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val colorScheme = remember(context, configuration, darkTheme, dynamicColor) {
        when {
            dynamicColor -> dynamicColorScheme(context, darkTheme)
            darkTheme -> OpenHikesDarkColorScheme
            else -> OpenHikesLightColorScheme
        }
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        content = content
    )
}

/**
 * Re-themes floating map chrome to [darkTheme] while preserving whether the enclosing
 * [OpenHikesTheme] uses Android dynamic color or the pinned OpenHikes fallback palette.
 */
@Composable
fun OpenHikesMapChromeTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    val currentScheme = MaterialTheme.colorScheme
    if (currentScheme.isDark == darkTheme) {
        content()
    } else {
        OpenHikesTheme(
            darkTheme = darkTheme,
            dynamicColor = !currentScheme.isOpenHikesFallbackPalette(),
            content = content
        )
    }
}

/**
 * The color scheme for things drawn on a map whose appearance is [darkTheme], such as the Offline
 * Maps country outlines, which have no theme of their own to wrap. Like [OpenHikesMapChromeTheme] it
 * keeps the enclosing scheme when its polarity already matches, and otherwise builds the other
 * polarity with dynamic color or the pinned OpenHikes palette, whichever the enclosing scheme uses.
 */
@Composable
fun rememberMapChromeColorScheme(darkTheme: Boolean): ColorScheme {
    val currentScheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(currentScheme, context, configuration, darkTheme) {
        when {
            currentScheme.isDark == darkTheme -> currentScheme
            currentScheme.isOpenHikesFallbackPalette() ->
                if (darkTheme) OpenHikesDarkColorScheme else OpenHikesLightColorScheme
            else -> dynamicColorScheme(context, darkTheme)
        }
    }
}

/**
 * The phone's wallpaper colors with OpenHikes's own accents. The wallpaper tints the dark surfaces
 * and the tertiary role; buttons, everything else drawn in an accent, and light cards keep the same
 * colors on every phone. Some phones also hand out a pale tonal container with black text on a dark
 * theme, and a light card too dark for teal text.
 */
internal fun dynamicColorScheme(context: Context, darkTheme: Boolean): ColorScheme = if (darkTheme) {
    dynamicDarkColorScheme(context).withAccentsOf(OpenHikesDarkColorScheme)
} else {
    dynamicLightColorScheme(context).withAccentsOf(OpenHikesLightColorScheme).copy(
        surfaceContainerLow = OpenHikesLightColorScheme.surfaceContainerLow,
        surfaceContainer = OpenHikesLightColorScheme.surfaceContainer,
        surfaceContainerHigh = OpenHikesLightColorScheme.surfaceContainerHigh,
        surfaceContainerHighest = OpenHikesLightColorScheme.surfaceContainerHighest
    )
}

private fun ColorScheme.withAccentsOf(scheme: ColorScheme): ColorScheme = copy(
    primary = scheme.primary,
    onPrimary = scheme.onPrimary,
    primaryContainer = scheme.primaryContainer,
    onPrimaryContainer = scheme.onPrimaryContainer,
    inversePrimary = scheme.inversePrimary,
    secondary = scheme.secondary,
    onSecondary = scheme.onSecondary,
    secondaryContainer = scheme.secondaryContainer,
    onSecondaryContainer = scheme.onSecondaryContainer
)

private fun ColorScheme.isOpenHikesFallbackPalette(): Boolean = (
    primary == OpenHikesLightColorScheme.primary &&
        surface == OpenHikesLightColorScheme.surface &&
        surfaceContainer == OpenHikesLightColorScheme.surfaceContainer
    ) ||
    (
        primary == OpenHikesDarkColorScheme.primary &&
            surface == OpenHikesDarkColorScheme.surface &&
            surfaceContainer == OpenHikesDarkColorScheme.surfaceContainer
        )
