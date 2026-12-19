package app.openhikes.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.dynamicColorScheme

/**
 * Wear OS Material 3, following the watch's dynamic colors when it has them and the phone's
 * outdoor-legible pine palette otherwise.
 */
@Composable
fun OpenHikesWatchTheme(useDynamicColor: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dynamic = if (useDynamicColor && !LocalInspectionMode.current) dynamicColorScheme(context) else null
    MaterialTheme(colorScheme = dynamic ?: PineWatchColorScheme, content = content)
}

/** The pine palette in every role of Wear Material 3's scheme ([PineWatchPalette]). */
internal val PineWatchColorScheme = ColorScheme(
    primary = Color(PineWatchPalette.PRIMARY),
    primaryDim = Color(PineWatchPalette.PRIMARY_DIM),
    primaryContainer = Color(PineWatchPalette.PRIMARY_CONTAINER),
    onPrimary = Color(PineWatchPalette.ON_PRIMARY),
    onPrimaryContainer = Color(PineWatchPalette.ON_PRIMARY_CONTAINER),
    secondary = Color(PineWatchPalette.SECONDARY),
    secondaryDim = Color(PineWatchPalette.SECONDARY_DIM),
    secondaryContainer = Color(PineWatchPalette.SECONDARY_CONTAINER),
    onSecondary = Color(PineWatchPalette.ON_SECONDARY),
    onSecondaryContainer = Color(PineWatchPalette.ON_SECONDARY_CONTAINER),
    tertiary = Color(PineWatchPalette.TERTIARY),
    tertiaryDim = Color(PineWatchPalette.TERTIARY_DIM),
    tertiaryContainer = Color(PineWatchPalette.TERTIARY_CONTAINER),
    onTertiary = Color(PineWatchPalette.ON_TERTIARY),
    onTertiaryContainer = Color(PineWatchPalette.ON_TERTIARY_CONTAINER),
    surfaceContainerLow = Color(PineWatchPalette.SURFACE_CONTAINER_LOW),
    surfaceContainer = Color(PineWatchPalette.SURFACE_CONTAINER),
    surfaceContainerHigh = Color(PineWatchPalette.SURFACE_CONTAINER_HIGH),
    onSurface = Color(PineWatchPalette.ON_SURFACE),
    onSurfaceVariant = Color(PineWatchPalette.ON_SURFACE_VARIANT),
    outline = Color(PineWatchPalette.OUTLINE),
    outlineVariant = Color(PineWatchPalette.OUTLINE_VARIANT),
    background = Color(PineWatchPalette.BACKGROUND),
    onBackground = Color(PineWatchPalette.ON_BACKGROUND),
    error = Color(PineWatchPalette.ERROR),
    errorDim = Color(PineWatchPalette.ERROR_DIM),
    errorContainer = Color(PineWatchPalette.ERROR_CONTAINER),
    onError = Color(PineWatchPalette.ON_ERROR),
    onErrorContainer = Color(PineWatchPalette.ON_ERROR_CONTAINER)
)
