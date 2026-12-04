package app.openhikes.core.designsystem.theme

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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

private const val DARK_SURFACE_LUMINANCE_THRESHOLD = 0.5f

/**
 * Top-level OpenHikes Material 3 Expressive theme with dynamic color support
 * and a high-contrast outdoor fallback palette.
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
            dynamicColor && darkTheme -> dynamicDarkColorScheme(context)
            dynamicColor -> dynamicLightColorScheme(context)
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
    val isCurrentlyDark = currentScheme.background.luminance() < DARK_SURFACE_LUMINANCE_THRESHOLD
    if (isCurrentlyDark == darkTheme) {
        content()
    } else {
        OpenHikesTheme(
            darkTheme = darkTheme,
            dynamicColor = !currentScheme.isOpenHikesFallbackPalette(),
            content = content
        )
    }
}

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
