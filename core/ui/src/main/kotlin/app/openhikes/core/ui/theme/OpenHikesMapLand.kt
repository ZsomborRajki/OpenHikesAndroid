package app.openhikes.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import app.openhikes.core.model.MapChrome

/**
 * The land the OpenHikes maps draw, in their light colors and their dark ones: what a route swatch
 * stands on, so a line is read beside the map as it is on it. The OpenHikes vector palettes draw
 * their land in these, and every other map draws a light page near enough to [Light].
 */
object OpenHikesMapLand {
    val Light: Color = Color(0xFFF2EFE9)
    val Dark: Color = Color(0xFF1C1E20)

    fun of(mapIsDark: Boolean): Color = if (mapIsDark) Dark else Light
}

/**
 * Whether a map of this chrome is drawn dark now: OpenHikes Dark and OpenHikes Terrain Dark at
 * every hour, and a map whose chrome follows the phone while the phone is dark. What is drawn over
 * a map, or beside it as it looks there, reads this rather than the phone's theme: a dark phone
 * over the light OpenHikes map still wants what a light map wants.
 */
@Composable
@ReadOnlyComposable
fun MapChrome.isDrawnDark(): Boolean = resolveDarkTheme(systemDarkTheme = isSystemInDarkTheme())
