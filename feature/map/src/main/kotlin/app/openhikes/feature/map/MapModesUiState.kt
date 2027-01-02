package app.openhikes.feature.map

import android.icu.text.ListFormatter
import androidx.compose.runtime.Immutable
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WordsLocale
import app.openhikes.core.ui.format.StorageSizeFormatter
import app.openhikes.core.ui.format.StorageSizeWords
import java.util.Locale

/**
 * Presentation model for a single map style card inside [MapModesScreen].
 */
@Immutable
data class MapStyleCardUiModel(val style: MapStyle, val isSelected: Boolean)

/**
 * Immutable UI state rendered by [MapModesScreen].
 */
@Immutable
data class MapModesUiState(
    val styles: List<MapStyleCardUiModel> = defaultStyleCards(),
    val selectedStyle: MapStyle = MapStyleCatalog.default,
    val showsHikingRoutes: Boolean = UserSettings.DEFAULT_SHOWS_HIKING_ROUTES,
    val installedCountryNames: List<String> = emptyList(),
    val installedByteCount: Long = 0L,
    val attribution: MapAttribution = MapAttribution.forMapModes(
        selected = MapStyleCatalog.default,
        showsHikingRoutes = UserSettings.DEFAULT_SHOWS_HIKING_ROUTES
    ),
    val saveError: Boolean = false,
    /** How many choices made here have failed to save: tells the same error twice apart. */
    val saveFailureCount: Int = 0,
    val showOfflineMapsTip: Boolean = false,
    /** The selected style cannot draw now, and the downloaded map is drawn in its place. */
    val showsDownloadedMapInstead: Boolean = false,
    /** False until the stored choice is read: before that, what is selected here is no one's choice. */
    val isLoaded: Boolean = true
) {
    val selectedStyleIndex: Int
        get() = styles.indexOfFirst { it.isSelected }.coerceAtLeast(0)
}

internal fun defaultStyleCards(selectedStyle: MapStyle = MapStyleCatalog.default): List<MapStyleCardUiModel> =
    MapStyleCatalog.all.map { style -> MapStyleCardUiModel(style = style, isSelected = style.id == selectedStyle.id) }

internal fun formatInstalledCountriesSummary(
    names: List<String>,
    installedByteCount: Long,
    emptySummary: String,
    installedTemplate: (joinedNames: String, formattedSize: String) -> String,
    sizeWords: StorageSizeWords,
    locale: Locale = Locale.getDefault()
): String {
    if (names.isEmpty()) return emptySummary
    val joined = ListFormatter.getInstance(WordsLocale.of(locale)).format(names)
    val size = StorageSizeFormatter.formatBytes(installedByteCount, sizeWords, locale)
    return installedTemplate(joined, size)
}
