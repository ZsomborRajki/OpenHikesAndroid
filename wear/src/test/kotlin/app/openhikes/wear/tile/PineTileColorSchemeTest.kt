package app.openhikes.wear.tile

import androidx.compose.ui.graphics.toArgb
import app.openhikes.wear.ui.PineWatchColorScheme
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * The tile takes ProtoLayout's own color scheme, so it is held to the watch's screens role by role:
 * the contrast `PineWatchColorSchemeTest` checks there holds on the tile too.
 */
class PineTileColorSchemeTest {
    @Test
    fun everyRoleIsTheWatchScreensColor() {
        val tile = PineTileColorScheme
        val screens = PineWatchColorScheme
        val roles = listOf(
            Triple("primary", tile.primary, screens.primary),
            Triple("primaryDim", tile.primaryDim, screens.primaryDim),
            Triple("primaryContainer", tile.primaryContainer, screens.primaryContainer),
            Triple("onPrimary", tile.onPrimary, screens.onPrimary),
            Triple("onPrimaryContainer", tile.onPrimaryContainer, screens.onPrimaryContainer),
            Triple("secondary", tile.secondary, screens.secondary),
            Triple("secondaryDim", tile.secondaryDim, screens.secondaryDim),
            Triple("secondaryContainer", tile.secondaryContainer, screens.secondaryContainer),
            Triple("onSecondary", tile.onSecondary, screens.onSecondary),
            Triple("onSecondaryContainer", tile.onSecondaryContainer, screens.onSecondaryContainer),
            Triple("tertiary", tile.tertiary, screens.tertiary),
            Triple("tertiaryDim", tile.tertiaryDim, screens.tertiaryDim),
            Triple("tertiaryContainer", tile.tertiaryContainer, screens.tertiaryContainer),
            Triple("onTertiary", tile.onTertiary, screens.onTertiary),
            Triple("onTertiaryContainer", tile.onTertiaryContainer, screens.onTertiaryContainer),
            Triple("surfaceContainerLow", tile.surfaceContainerLow, screens.surfaceContainerLow),
            Triple("surfaceContainer", tile.surfaceContainer, screens.surfaceContainer),
            Triple("surfaceContainerHigh", tile.surfaceContainerHigh, screens.surfaceContainerHigh),
            Triple("onSurface", tile.onSurface, screens.onSurface),
            Triple("onSurfaceVariant", tile.onSurfaceVariant, screens.onSurfaceVariant),
            Triple("outline", tile.outline, screens.outline),
            Triple("outlineVariant", tile.outlineVariant, screens.outlineVariant),
            Triple("background", tile.background, screens.background),
            Triple("onBackground", tile.onBackground, screens.onBackground),
            Triple("error", tile.error, screens.error),
            Triple("errorDim", tile.errorDim, screens.errorDim),
            Triple("errorContainer", tile.errorContainer, screens.errorContainer),
            Triple("onError", tile.onError, screens.onError),
            Triple("onErrorContainer", tile.onErrorContainer, screens.onErrorContainer)
        )

        for ((role, onTile, onScreens) in roles) {
            assertWithMessage(role).that(onTile.staticArgb).isEqualTo(onScreens.toArgb())
        }
    }
}
