package app.openhikes.feature.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.ui.components.CommunityRowMark
import app.openhikes.core.ui.components.HikeLineLookup
import app.openhikes.core.ui.components.HikeRow
import app.openhikes.core.ui.components.LibraryUnavailableNotice
import app.openhikes.core.ui.components.PlaceSearchRow
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque

private val ListHorizontalPadding = 16.dp
private val ListBottomPadding = 20.dp
private val ItemSpacing = 10.dp
private val CommunityRowCornerRadius = 20.dp
private val CommunityRowMinHeight = 64.dp
private val SavedChipCornerRadius = 12.dp
private val FallbackSpinnerSize = 18.dp
private val FallbackSpinnerStroke = 2.dp

/**
 * Stateless Material 3 Expressive unified search results list combining:
 * 1. Matching personal hikes (*Your Hikes*), or that this launch could not open them
 * 2. Matching OpenStreetMap waymarked trails (*Community Hikes* + OSM attribution)
 * 3. Region-biased map places (*Maps*)
 * 4. *Search Maps for “…”* fallback offer when none of the three has matched yet
 * 5. Standing *Near Here* Community trails when browsing the Community tab
 */
@Composable
fun MapSearchResultsPane(
    uiState: MapSearchUiState,
    onSelectHike: (HikeId) -> Unit,
    onSelectCommunityListing: (CommunityListing) -> Unit,
    onSelectPlace: (MapPlaceSuggestion) -> Unit,
    onSubmitQuery: () -> Unit,
    modifier: Modifier = Modifier,
    lines: HikeLineLookup<HikeId> = HikeLineLookup.None,
    communityLines: HikeLineLookup<String> = HikeLineLookup.None
) {
    val trimmedQuery = uiState.query.trim()
    val showsLibraryNotice = uiState.isLibraryUnavailable && trimmedQuery.isNotEmpty()
    val listState = rememberLazyListState()
    KeepStartWhenNoticeLands(showsNotice = showsLibraryNotice, listState = listState)
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(
            start = ListHorizontalPadding,
            end = ListHorizontalPadding,
            top = 4.dp,
            bottom = ListBottomPadding
        ),
        verticalArrangement = Arrangement.spacedBy(ItemSpacing),
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.MAP_SEARCH_RESULTS)
    ) {
        if (showsLibraryNotice) {
            item(key = "library-unavailable") { LibraryUnavailableNotice() }
        }
        hikeMatchesSection(uiState = uiState, lines = lines, onSelectHike = onSelectHike)
        communityMatchesSection(
            uiState = uiState,
            lines = communityLines,
            onSelectCommunityListing = onSelectCommunityListing
        )
        placeSuggestionsSection(uiState = uiState, onSelectPlace = onSelectPlace)
        fallbackSearchSection(
            trimmedQuery = trimmedQuery,
            showFallback = trimmedQuery.isNotEmpty() && !uiState.hasDirectMatches,
            isSubmittingPlace = uiState.isSubmittingPlace,
            onSubmitQuery = onSubmitQuery
        )
        nearbyCommunitySection(
            uiState = uiState,
            lines = communityLines,
            onSelectCommunityListing = onSelectCommunityListing
        )
    }
}

/**
 * Keeps [listState] at its start when the notice lands there. A list holds on to the row it shows
 * first, so without this the notice would come in above *Near Here* as the hiker types and stay out
 * of sight, and the search would read as if no saved hike matched. A list scrolled past its first
 * row stays where the hiker left it.
 */
@Composable
private fun KeepStartWhenNoticeLands(showsNotice: Boolean, listState: LazyListState) {
    var wasShown by remember { mutableStateOf(showsNotice) }
    SideEffect {
        // Before this frame's layout, so the list still stands where it did without the notice.
        if (showsNotice && !wasShown && listState.firstVisibleItemIndex == 0) listState.requestScrollToItem(0)
        wasShown = showsNotice
    }
}

private fun LazyListScope.hikeMatchesSection(
    uiState: MapSearchUiState,
    lines: HikeLineLookup<HikeId>,
    onSelectHike: (HikeId) -> Unit
) {
    if (uiState.matchingHikes.isEmpty()) return
    item(key = "section-your-hikes") {
        SearchSectionHeading(
            title = stringResource(R.string.map_search_section_your_hikes),
            tag = OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER
        )
    }
    items(items = uiState.matchingHikes, key = { "hike-${it.id.value}" }) { hike ->
        HikeRow(
            hike = hike,
            distanceUnit = uiState.distanceUnit,
            isSelected = hike.id == uiState.selectedHikeId,
            walkPhase = if (hike.id == uiState.walkedHikeId) uiState.walkedPhase else null,
            isRecording = hike.id == uiState.recordingHikeId,
            onClick = { onSelectHike(hike.id) },
            lines = lines
        )
    }
}

private fun LazyListScope.communityMatchesSection(
    uiState: MapSearchUiState,
    lines: HikeLineLookup<String>,
    onSelectCommunityListing: (CommunityListing) -> Unit
) {
    if (uiState.matchingCommunityListings.isEmpty()) return
    item(key = "section-community-matches") {
        SearchSectionHeading(
            title = stringResource(R.string.map_search_section_community),
            tag = OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER
        )
    }
    items(items = uiState.matchingCommunityListings, key = { "community-match-${it.id}" }) { listing ->
        MapSearchCommunityRow(
            listing = listing,
            distanceUnit = uiState.distanceUnit,
            isImported = listing.id in uiState.importedHikesByListingId,
            lines = lines,
            onClick = { onSelectCommunityListing(listing) }
        )
    }
    if (uiState.hasCuratedMatches) {
        item(key = "section-community-matches-credit") {
            OsmSearchCreditFooter()
        }
    }
}

private fun LazyListScope.placeSuggestionsSection(
    uiState: MapSearchUiState,
    onSelectPlace: (MapPlaceSuggestion) -> Unit
) {
    if (uiState.placeSuggestions.isEmpty()) return
    if (uiState.matchingHikes.isNotEmpty() || uiState.matchingCommunityListings.isNotEmpty()) {
        item(key = "section-places") {
            SearchSectionHeading(
                title = stringResource(R.string.map_search_section_maps),
                tag = OpenHikesTestTags.MAP_SEARCH_PLACES_HEADER
            )
        }
    }
    itemsIndexed(
        items = uiState.placeSuggestions,
        key = { index, suggestion -> "place-$index-${suggestion.id}" }
    ) { index, suggestion ->
        PlaceSearchRow(
            iconRes = OpenHikesIcons.Place,
            title = suggestion.title,
            subtitle = suggestion.subtitle,
            onClick = { onSelectPlace(suggestion) },
            modifier = Modifier.testTag(OpenHikesTestTags.mapPlaceSuggestion(index))
        )
    }
}

private fun LazyListScope.fallbackSearchSection(
    trimmedQuery: String,
    showFallback: Boolean,
    isSubmittingPlace: Boolean,
    onSubmitQuery: () -> Unit
) {
    if (!showFallback) return
    item(key = "section-search-fallback") {
        PlaceSearchRow(
            iconRes = OpenHikesIcons.Search,
            title = stringResource(R.string.map_search_fallback_title, trimmedQuery),
            subtitle = "",
            enabled = !isSubmittingPlace,
            iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
            iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
            trailingContent = if (isSubmittingPlace) {
                {
                    CircularProgressIndicator(
                        strokeWidth = FallbackSpinnerStroke,
                        modifier = Modifier.size(FallbackSpinnerSize)
                    )
                }
            } else {
                null
            },
            onClick = onSubmitQuery,
            modifier = Modifier.testTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK)
        )
    }
}

private fun LazyListScope.nearbyCommunitySection(
    uiState: MapSearchUiState,
    lines: HikeLineLookup<String>,
    onSelectCommunityListing: (CommunityListing) -> Unit
) {
    if (!uiState.isBrowsingCommunity || uiState.nearbyCommunityListings.isEmpty()) return
    item(key = "section-near-here") {
        SearchSectionHeading(
            title = stringResource(R.string.map_search_section_near_here),
            tag = OpenHikesTestTags.MAP_SEARCH_NEAR_HERE_HEADER
        )
    }
    items(items = uiState.nearbyCommunityListings, key = { "community-nearby-${it.id}" }) { listing ->
        MapSearchCommunityRow(
            listing = listing,
            distanceUnit = uiState.distanceUnit,
            isImported = listing.id in uiState.importedHikesByListingId,
            lines = lines,
            onClick = { onSelectCommunityListing(listing) }
        )
    }
    if (uiState.hasCuratedNearby) {
        item(key = "section-near-here-credit") {
            OsmSearchCreditFooter()
        }
    }
}

@Composable
private fun SearchSectionHeading(title: String, tag: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 4.dp, top = 4.dp)
            .semantics { heading() }
            .testTag(tag)
    )
}

@Composable
private fun OsmSearchCreditFooter() {
    Text(
        text = stringResource(R.string.map_search_osm_credit),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .testTag(OpenHikesTestTags.COMMUNITY_OSM_CREDIT)
    )
}

@Composable
private fun MapSearchCommunityRow(
    listing: CommunityListing,
    distanceUnit: DistanceUnit,
    isImported: Boolean,
    lines: HikeLineLookup<String>,
    onClick: () -> Unit
) {
    val tint = parseHexColorOrDefault(listing.tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val distance = listing.distanceMeters
        .takeIf { it > 0.0 }
        ?.let { HikeMetricsFormatter.formatDistance(it, distanceUnit) }
    val status = if (listing.isListedOnly) {
        stringResource(app.openhikes.core.ui.R.string.community_listing_route_not_loaded)
    } else {
        null
    }
    val subtitle = listOfNotNull(
        distance,
        status,
        listing.facts.waymark?.ref?.takeIf { it.isNotBlank() },
        listing.facts.betweenText?.takeIf { it.isNotBlank() }
    ).joinToString(" · ")
    Surface(
        shape = RoundedCornerShape(CommunityRowCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = CommunityRowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.communityHikeRow(listing.id))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            CommunityRowMark(listingId = listing.id, tint = tint, lines = lines)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = listing.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isImported) SavedBadgeChip()
        }
    }
}

@Composable
private fun SavedBadgeChip() {
    Surface(
        shape = RoundedCornerShape(SavedChipCornerRadius),
        color = MaterialTheme.colorScheme.primaryContainer
    ) {
        Text(
            text = stringResource(R.string.map_search_saved_badge),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
