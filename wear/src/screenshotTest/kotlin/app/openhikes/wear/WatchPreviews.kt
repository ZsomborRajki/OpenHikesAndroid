package app.openhikes.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.TimeSource
import androidx.wear.compose.material3.TimeText
import androidx.wear.tooling.preview.devices.WearDevices
import app.openhikes.wear.ui.OpenHikesWatchTheme
import androidx.wear.tiles.tooling.preview.Preview as TilePreview

/*
 * The watch's screenshot matrix, in one place so every screen and the tile are recorded alike: a
 * small (192 dp) and a large (227 dp) round watch, the largest font size Wear OS offers, and French,
 * the translation whose strings on these screens are the longest of the watch's sixteen (about a
 * third longer than English), alone and at the largest size.
 *
 * A new screen needs one function marked `@PreviewTest` and `@WatchScreenPreviews` that draws its
 * stateless screen inside `WatchScreenshotHost`; a new tile layout needs one marked `@PreviewTest`
 * and `@WatchTilePreviews` that returns its `TilePreviewData`.
 */

/** The largest of Wear OS's font sizes, as Wear Compose's own `@WearPreviewFontScales` ends. */
private const val LARGEST_FONT_SCALE = 1.24f

/**
 * The translation with the longest strings on the watch's screens, measured over its `values-*`.
 *
 * The renderer switches the resources to it but leaves the JVM's default locale in English, so the
 * figures `WatchFigureFormatter` formats with `Locale.getDefault()` keep English number style in
 * these goldens (`5.2 km`, not `5,2 km`). On a watch both follow the system language.
 */
private const val LONG_WORDS_LOCALE = "fr"

private const val WATCH_GROUND = 0xFF000000

@Preview(
    name = "Small Round",
    device = WearDevices.SMALL_ROUND,
    showSystemUi = true,
    showBackground = true,
    backgroundColor = WATCH_GROUND
)
@Preview(
    name = "Large Round",
    device = WearDevices.LARGE_ROUND,
    showSystemUi = true,
    showBackground = true,
    backgroundColor = WATCH_GROUND
)
@Preview(
    name = "Small Round Largest Font",
    device = WearDevices.SMALL_ROUND,
    fontScale = LARGEST_FONT_SCALE,
    showSystemUi = true,
    showBackground = true,
    backgroundColor = WATCH_GROUND
)
@Preview(
    name = "Small Round French",
    device = WearDevices.SMALL_ROUND,
    locale = LONG_WORDS_LOCALE,
    showSystemUi = true,
    showBackground = true,
    backgroundColor = WATCH_GROUND
)
@Preview(
    name = "Small Round French Largest Font",
    device = WearDevices.SMALL_ROUND,
    locale = LONG_WORDS_LOCALE,
    fontScale = LARGEST_FONT_SCALE,
    showSystemUi = true,
    showBackground = true,
    backgroundColor = WATCH_GROUND
)
annotation class WatchScreenPreviews

@TilePreview(name = "Small Round", device = WearDevices.SMALL_ROUND)
@TilePreview(name = "Large Round", device = WearDevices.LARGE_ROUND)
@TilePreview(name = "Small Round Largest Font", device = WearDevices.SMALL_ROUND, fontScale = LARGEST_FONT_SCALE)
@TilePreview(name = "Small Round French", device = WearDevices.SMALL_ROUND, locale = LONG_WORDS_LOCALE)
@TilePreview(
    name = "Small Round French Largest Font",
    device = WearDevices.SMALL_ROUND,
    locale = LONG_WORDS_LOCALE,
    fontScale = LARGEST_FONT_SCALE
)
annotation class WatchTilePreviews

/**
 * A watch screen as the app shows it: the watch theme with its pine palette (a preview has no
 * wallpaper to take colors from) and the app scaffold's curved time at the top, stopped at 10:10 so
 * the goldens never change with the clock.
 */
@Composable
fun WatchScreenshotHost(content: @Composable () -> Unit) {
    OpenHikesWatchTheme(useDynamicColor = false) {
        AppScaffold(timeText = { TimeText(timeSource = StoppedTimeSource) }) {
            content()
        }
    }
}

private object StoppedTimeSource : TimeSource {
    @Composable
    override fun currentTime(): String = "10:10"
}
