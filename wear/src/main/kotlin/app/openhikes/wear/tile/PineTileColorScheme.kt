package app.openhikes.wear.tile

import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.types.LayoutColor
import app.openhikes.wear.ui.PineWatchPalette

/**
 * The tile's colors on a watch without dynamic colors: the watch app's pine palette, not Material
 * 3's default purple. A watch with dynamic colors draws the tile in those.
 */
internal val PineTileColorScheme = ColorScheme(
    primary = LayoutColor(PineWatchPalette.PRIMARY),
    primaryDim = LayoutColor(PineWatchPalette.PRIMARY_DIM),
    primaryContainer = LayoutColor(PineWatchPalette.PRIMARY_CONTAINER),
    onPrimary = LayoutColor(PineWatchPalette.ON_PRIMARY),
    onPrimaryContainer = LayoutColor(PineWatchPalette.ON_PRIMARY_CONTAINER),
    secondary = LayoutColor(PineWatchPalette.SECONDARY),
    secondaryContainer = LayoutColor(PineWatchPalette.SECONDARY_CONTAINER),
    onSecondary = LayoutColor(PineWatchPalette.ON_SECONDARY),
    onSecondaryContainer = LayoutColor(PineWatchPalette.ON_SECONDARY_CONTAINER),
    tertiary = LayoutColor(PineWatchPalette.TERTIARY),
    tertiaryContainer = LayoutColor(PineWatchPalette.TERTIARY_CONTAINER),
    onTertiary = LayoutColor(PineWatchPalette.ON_TERTIARY),
    onTertiaryContainer = LayoutColor(PineWatchPalette.ON_TERTIARY_CONTAINER)
)
