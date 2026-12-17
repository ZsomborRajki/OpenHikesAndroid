package app.openhikes.feature.trailmaker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.TrailPlaceKindChips
import app.openhikes.core.ui.components.iconRes
import app.openhikes.core.ui.components.labelRes
import app.openhikes.core.ui.components.tintColor
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val PlacesCardCornerRadius = 20.dp
private val PlacesCardPadding = 16.dp
private val PlacesCardSpacing = 8.dp
private val PlaceRowMinHeight = 48.dp
private val PlaceRowIconSize = 22.dp
private val PlaceRowSpacing = 12.dp
private const val SUBTITLE_SEPARATOR = " · "

/** The maker's *Search This Area* section, for a launch that can search for places. */
internal fun LazyListScope.trailMakerPlacesItem(uiState: TrailMakerUiState, onAction: (TrailMakerAction) -> Unit) {
    if (!uiState.places.isAvailable) return
    item(key = "places") {
        TrailMakerPlacesCard(places = uiState.places, enabled = uiState.isEditingEnabled, onAction = onAction)
    }
}

/**
 * *Search This Area* in Trail Maker: the kinds of place a search on the map asks for (the chips
 * *Places Around Trail* shares), what the last search said, and every place it found, so each pin
 * has a row TalkBack and Switch Access can reach.
 */
@Composable
internal fun TrailMakerPlacesCard(
    places: TrailMakerPlacesState,
    enabled: Boolean,
    onAction: (TrailMakerAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(PlacesCardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.TRAIL_MAKER_PLACES)
    ) {
        Column(
            modifier = Modifier.padding(PlacesCardPadding),
            verticalArrangement = Arrangement.spacedBy(PlacesCardSpacing)
        ) {
            Text(
                text = stringResource(R.string.trail_places_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(R.string.trail_places_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TrailPlaceKindChips(
                shownSymbols = places.shownSymbols,
                onToggleSymbol = { symbol, visible -> onAction(TrailMakerAction.TogglePlaceKind(symbol, visible)) },
                enabled = enabled
            )
            placesStatusText(places)?.let { status ->
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(OpenHikesTestTags.TRAIL_MAKER_PLACES_STATUS)
                )
            }
            places.rows.forEach { row ->
                FoundPlaceRow(
                    row = row,
                    enabled = enabled,
                    onOpen = { onAction(TrailMakerAction.OpenFoundPlace(row.id)) }
                )
            }
        }
    }
}

/**
 * One line about the search: under way, or what the last one said. An area too wide to ask about is
 * said here too, since the pill on the map can only be dimmed.
 */
@Composable
private fun placesStatusText(places: TrailMakerPlacesState): String? = when {
    places.isSearching -> stringResource(R.string.trail_places_searching)
    places.notice != null -> placeSearchNoticeText(places.notice)
    !places.canSearchArea && places.shownSymbols.isNotEmpty() -> stringResource(R.string.trail_places_zoom_in)
    else -> null
}

@Composable
private fun placeSearchNoticeText(notice: TrailPlaceSearchNotice): String = when (notice) {
    TrailPlaceSearchNotice.NOTHING_HERE -> stringResource(R.string.trail_places_nothing_here)
    TrailPlaceSearchNotice.EVERYTHING_HELD -> stringResource(R.string.trail_places_everything_held)
    TrailPlaceSearchNotice.OFFLINE -> stringResource(R.string.trail_notice_offline)
    TrailPlaceSearchNotice.RATE_LIMITED -> stringResource(R.string.trail_notice_rate_limited)
    TrailPlaceSearchNotice.UNAVAILABLE -> stringResource(R.string.trail_notice_unavailable)
}

@Composable
private fun FoundPlaceRow(row: TrailFoundPlaceRow, enabled: Boolean, onOpen: () -> Unit) {
    val title = foundPlaceTitle(row.name, row.symbol)
    val subtitle = foundPlaceSubtitle(row.name, row.symbol, row.isOnTheLine)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PlaceRowSpacing),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = PlaceRowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.trailMakerFoundPlace(row.id))
    ) {
        Icon(
            painter = painterResource(row.symbol.iconRes()),
            contentDescription = null,
            tint = row.symbol.tintColor(),
            modifier = Modifier.size(PlaceRowIconSize)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** A found place's heading: its name, or its kind for the many OpenStreetMap leaves unnamed. */
@Composable
internal fun foundPlaceTitle(name: String, symbol: TrailPlaceSymbol?): String =
    name.ifBlank { stringResource(symbol?.labelRes() ?: CoreUiR.string.place_unnamed_fallback) }

/** The line under it: its kind when the heading is its name, and *On Trail* when the line passes it. */
@Composable
internal fun foundPlaceSubtitle(name: String, symbol: TrailPlaceSymbol?, isOnTheLine: Boolean): String? {
    val kind = if (name.isNotBlank() && symbol != null) stringResource(symbol.labelRes()) else null
    val onTrail = if (isOnTheLine) stringResource(R.string.trail_places_on_trail) else null
    return listOfNotNull(kind, onTrail).joinToString(SUBTITLE_SEPARATOR).ifEmpty { null }
}
