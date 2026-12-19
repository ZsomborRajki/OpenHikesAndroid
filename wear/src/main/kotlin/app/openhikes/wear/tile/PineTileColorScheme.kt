package app.openhikes.wear.tile

import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.types.LayoutColor
import app.openhikes.wear.ui.PineWatchPalette

/**
 * The tile's colors on a watch without dynamic colors: the watch app's pine palette in every role,
 * as its screens take it, never Material 3's default purple. A watch with dynamic colors draws the
 * tile in those.
 */
internal val PineTileColorScheme = ColorScheme(
    primary = LayoutColor(PineWatchPalette.PRIMARY),
    primaryDim = LayoutColor(PineWatchPalette.PRIMARY_DIM),
    primaryContainer = LayoutColor(PineWatchPalette.PRIMARY_CONTAINER),
    onPrimary = LayoutColor(PineWatchPalette.ON_PRIMARY),
    onPrimaryContainer = LayoutColor(PineWatchPalette.ON_PRIMARY_CONTAINER),
    secondary = LayoutColor(PineWatchPalette.SECONDARY),
    secondaryDim = LayoutColor(PineWatchPalette.SECONDARY_DIM),
    secondaryContainer = LayoutColor(PineWatchPalette.SECONDARY_CONTAINER),
    onSecondary = LayoutColor(PineWatchPalette.ON_SECONDARY),
    onSecondaryContainer = LayoutColor(PineWatchPalette.ON_SECONDARY_CONTAINER),
    tertiary = LayoutColor(PineWatchPalette.TERTIARY),
    tertiaryDim = LayoutColor(PineWatchPalette.TERTIARY_DIM),
    tertiaryContainer = LayoutColor(PineWatchPalette.TERTIARY_CONTAINER),
    onTertiary = LayoutColor(PineWatchPalette.ON_TERTIARY),
    onTertiaryContainer = LayoutColor(PineWatchPalette.ON_TERTIARY_CONTAINER),
    surfaceContainerLow = LayoutColor(PineWatchPalette.SURFACE_CONTAINER_LOW),
    surfaceContainer = LayoutColor(PineWatchPalette.SURFACE_CONTAINER),
    surfaceContainerHigh = LayoutColor(PineWatchPalette.SURFACE_CONTAINER_HIGH),
    onSurface = LayoutColor(PineWatchPalette.ON_SURFACE),
    onSurfaceVariant = LayoutColor(PineWatchPalette.ON_SURFACE_VARIANT),
    outline = LayoutColor(PineWatchPalette.OUTLINE),
    outlineVariant = LayoutColor(PineWatchPalette.OUTLINE_VARIANT),
    background = LayoutColor(PineWatchPalette.BACKGROUND),
    onBackground = LayoutColor(PineWatchPalette.ON_BACKGROUND),
    error = LayoutColor(PineWatchPalette.ERROR),
    errorDim = LayoutColor(PineWatchPalette.ERROR_DIM),
    errorContainer = LayoutColor(PineWatchPalette.ERROR_CONTAINER),
    onError = LayoutColor(PineWatchPalette.ON_ERROR),
    onErrorContainer = LayoutColor(PineWatchPalette.ON_ERROR_CONTAINER)
)
