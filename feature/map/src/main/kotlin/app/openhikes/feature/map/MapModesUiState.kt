package app.openhikes.feature.map

import android.icu.text.ListFormatter
import androidx.compose.runtime.Immutable
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleTapAction
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.format.StorageSizeFormatter
import app.openhikes.core.ui.format.StorageSizeWords
import java.util.Locale

/**
 * Presentation model for a single map style card inside [MapModesScreen].
 *
 * [isUsable] is whether this build can draw the style at all (its key is in the build); a style it
 * cannot draw says so and is never offered for sale. [tapAction] is what a tap on a drawable card
 * does: choose it, open the OpenHikes Pro paywall, or wait for Google Play to answer.
 */
@Immutable
data class MapStyleCardUiModel(
    val style: MapStyle,
    val isSelected: Boolean,
    val isUsable: Boolean,
    val tapAction: MapStyleTapAction = MapStyleTapAction.SELECT
)

/**
 * Immutable UI state rendered by [MapModesScreen].
 *
 * [selectedStyle] is the hiker's choice. It is the map drawn, except when [lockedChoice] is set:
 * the choice is a Pro style OpenHikes Pro does not unlock now, so its card stays selected and
 * locked, the free OpenHikes map is drawn, and the screen says so.
 */
@Immutable
data class MapModesUiState(
    val styles: List<MapStyleCardUiModel> = defaultStyleCards(),
    val selectedStyle: MapStyle = MapStyleCatalog.default,
    val showsHikingRoutes: Boolean = UserSettings.DEFAULT_SHOWS_HIKING_ROUTES,
    val installedCountryNames: List<String> = emptyList(),
    val installedByteCount: Long = 0L,
    val hasMissingApiKeyStyles: Boolean = MapProviderKeys.Empty.hasMissingKeys(),
    /** Some card is locked behind OpenHikes Pro, so the footer says what the lock means. */
    val hasLockedStyles: Boolean = false,
    /** The hiker's chosen Pro style while Pro is not held: drawn as the free map until it is. */
    val lockedChoice: MapStyle? = null,
    val attribution: MapAttribution = MapAttribution.forMapModes(
        selected = MapStyleCatalog.default,
        showsHikingRoutes = UserSettings.DEFAULT_SHOWS_HIKING_ROUTES,
        picturedStyles = MapStyleCatalog.usableStyles(MapProviderKeys.Empty)
    ),
    val saveError: Boolean = false,
    val showOfflineMapsTip: Boolean = false,
    /** The selected style cannot draw now, and the downloaded map is drawn in its place. */
    val showsDownloadedMapInstead: Boolean = false
) {
    val selectedStyleIndex: Int
        get() = styles.indexOfFirst { it.isSelected }.coerceAtLeast(0)
}

internal fun defaultStyleCards(
    selectedStyle: MapStyle = MapStyleCatalog.default,
    keys: MapProviderKeys = MapProviderKeys.Empty,
    entitlement: ProEntitlement = ProEntitlement.NOT_ENTITLED
): List<MapStyleCardUiModel> = MapStyleCatalog.all.map { style ->
    val isUsable = style.isUsable(keys)
    MapStyleCardUiModel(
        style = style,
        isSelected = style.id == selectedStyle.id,
        isUsable = isUsable,
        tapAction = if (isUsable) entitlement.tapAction(style) else MapStyleTapAction.SELECT
    )
}

internal fun formatInstalledCountriesSummary(
    names: List<String>,
    installedByteCount: Long,
    emptySummary: String,
    installedTemplate: (joinedNames: String, formattedSize: String) -> String,
    sizeWords: StorageSizeWords,
    locale: Locale = Locale.getDefault()
): String {
    if (names.isEmpty()) return emptySummary
    val joined = ListFormatter.getInstance(locale).format(names)
    val size = StorageSizeFormatter.formatBytes(installedByteCount, sizeWords, locale)
    return installedTemplate(joined, size)
}
