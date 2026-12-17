package app.openhikes.feature.community

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.components.CommunityRowMark
import app.openhikes.core.ui.components.HikeLineLookup
import app.openhikes.core.ui.components.rememberHikeLineLookup
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque

private val HorizontalPadding = 16.dp
private val ContentSpacing = 12.dp
private val ListBottomPadding = 20.dp
private val RowMinHeight = 64.dp
private val GlyphContainerSize = 40.dp
private val GlyphIconSize = 20.dp
private val CardCornerRadius = 20.dp
private val BadgeCornerRadius = 12.dp
private val SpinnerSize = 16.dp
private val TouchTargetMinHeight = 48.dp

/**
 * Stateful Community browse pane embedded inside the root sheet/side panel when the *Community*
 * segment is active.
 */
@Composable
fun CommunityBrowseRoute(
    searchQuery: String,
    onOpenPreview: (String) -> Unit,
    onOpenSavedHike: (HikeId) -> Unit,
    onOpenRecording: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CommunityBrowseViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Collected here and handed down unread: only each row's tile reads it.
    val lines = rememberHikeLineLookup(viewModel.rowLines.collectAsStateWithLifecycle())

    LaunchedEffect(Unit) {
        viewModel.onStartBrowsing()
    }
    LaunchedEffect(searchQuery) {
        viewModel.onSearchQueryChanged(searchQuery)
    }

    CommunityBrowseScreen(
        uiState = uiState,
        searchQuery = searchQuery,
        onSelectListing = { listing ->
            val savedId = uiState.importedHikesByListingId[listing.id]
            if (savedId != null) {
                onOpenSavedHike(savedId)
            } else {
                onOpenPreview(listing.id)
            }
        },
        onOpenActiveHike = { active ->
            if (active.isRecording) {
                onOpenRecording()
            } else {
                active.hikeId?.let(onOpenSavedHike)
            }
        },
        onRetry = viewModel::onRetry,
        modifier = modifier,
        lines = lines
    )
}

/**
 * Stateless Material 3 Expressive Community browse list shared across runtime, tests, and
 * screenshot suites.
 */
@Composable
fun CommunityBrowseScreen(
    uiState: CommunityBrowseUiState,
    searchQuery: String,
    onSelectListing: (CommunityListing) -> Unit,
    onOpenActiveHike: (ActiveCommunityHikeBanner) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    lines: HikeLineLookup<String> = HikeLineLookup.None
) {
    val isFiltering = searchQuery.isNotBlank()
    val displayedListings = if (isFiltering) uiState.matchingListings else uiState.listings
    val showOsmCredit = if (isFiltering) uiState.hasCuratedMatches else uiState.hasCuratedListings

    LazyColumn(
        contentPadding = PaddingValues(
            start = HorizontalPadding,
            end = HorizontalPadding,
            top = 4.dp,
            bottom = ListBottomPadding
        ),
        verticalArrangement = Arrangement.spacedBy(ContentSpacing),
        modifier = modifier.fillMaxSize()
    ) {
        uiState.activeHike?.let { active ->
            item(key = "community-active-hike") {
                ActiveHikePinnedCard(
                    banner = active,
                    distanceUnit = uiState.distanceUnit,
                    onClick = { onOpenActiveHike(active) }
                )
            }
        }
        item(key = "community-section-header") {
            CommunitySectionHeader(
                areaName = uiState.areaName,
                isLoading = uiState.phase == CommunityBrowsePhase.LOADING ||
                    uiState.phase == CommunityBrowsePhase.REFRESHING
            )
        }
        if (!isFiltering && uiState.phase == CommunityBrowsePhase.FAILED && displayedListings.isNotEmpty()) {
            item(key = "community-refresh-failure") {
                RefreshFailureBanner(
                    outage = uiState.failureOutage ?: CuratedTrailOutage.UNAVAILABLE,
                    onRetry = onRetry
                )
            }
        }
        communityListingItems(
            uiState = uiState,
            displayedListings = displayedListings,
            isFiltering = isFiltering,
            lines = lines,
            onSelectListing = onSelectListing,
            onRetry = onRetry
        )
        communityFooterItems(
            showZoomFooter = !isFiltering && uiState.isZoomTooWide && displayedListings.isNotEmpty(),
            showOsmCredit = showOsmCredit
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.communityListingItems(
    uiState: CommunityBrowseUiState,
    displayedListings: List<CommunityListing>,
    isFiltering: Boolean,
    lines: HikeLineLookup<String>,
    onSelectListing: (CommunityListing) -> Unit,
    onRetry: () -> Unit
) {
    if (displayedListings.isEmpty()) {
        item(key = "community-empty-state") {
            CommunityEmptyCard(
                isFiltering = isFiltering,
                isZoomTooWide = uiState.isZoomTooWide,
                phase = uiState.phase,
                failureOutage = uiState.failureOutage,
                onRetry = onRetry
            )
        }
    } else {
        items(items = displayedListings, key = { it.id }) { listing ->
            CommunityHikeRow(
                listing = listing,
                distanceUnit = uiState.distanceUnit,
                isImported = listing.id in uiState.importedHikesByListingId,
                onClick = { onSelectListing(listing) },
                lines = lines
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.communityFooterItems(
    showZoomFooter: Boolean,
    showOsmCredit: Boolean
) {
    if (showZoomFooter) {
        item(key = "community-zoom-footer") {
            Text(
                text = stringResource(R.string.community_zoom_in_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
    if (showOsmCredit) {
        item(key = "community-osm-credit") {
            Text(
                text = stringResource(R.string.community_osm_list_credit),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .testTag(OpenHikesTestTags.COMMUNITY_OSM_CREDIT)
            )
        }
    }
}

@Composable
private fun ActiveHikePinnedCard(banner: ActiveCommunityHikeBanner, distanceUnit: DistanceUnit, onClick: () -> Unit) {
    val tint = parseHexColorOrDefault(banner.tintHex, MaterialTheme.colorScheme.primary)
    val badgeText = stringResource(
        if (banner.isRecording) R.string.community_active_recording_badge else R.string.community_active_walking_badge
    )
    Surface(
        shape = RoundedCornerShape(CardCornerRadius),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            CommunityRowIconBadge(
                iconRes = if (banner.isRecording) OpenHikesIcons.Record else OpenHikesIcons.Hiking,
                tint = tint,
                backgroundAlpha = 0.18f
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = banner.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (banner.distanceMeters > 0.0) {
                    Text(
                        text = HikeMetricsFormatter.formatDistance(banner.distanceMeters, distanceUnit),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(BadgeCornerRadius),
                color = tint,
                contentColor = Color.White
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun CommunityRowIconBadge(iconRes: Int, tint: Color, backgroundAlpha: Float) {
    Surface(
        shape = CircleShape,
        color = tint.copy(alpha = backgroundAlpha),
        modifier = Modifier.size(GlyphContainerSize)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(GlyphIconSize)
            )
        }
    }
}

@Composable
private fun CommunitySectionHeader(areaName: String?, isLoading: Boolean) {
    val headingText = if (areaName.isNullOrBlank()) {
        stringResource(R.string.community_section_default_title)
    } else {
        stringResource(R.string.community_section_near_area, areaName)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp)
    ) {
        Text(
            text = headingText,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() }
        )
        if (isLoading) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier.size(SpinnerSize)
            )
        }
    }
}

@Composable
fun CommunityHikeRow(
    listing: CommunityListing,
    distanceUnit: DistanceUnit,
    isImported: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    lines: HikeLineLookup<String> = HikeLineLookup.None
) {
    val context = LocalContext.current
    val tint = parseHexColorOrDefault(listing.tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val subtitle = CommunityFormatters.formatListingSubtitle(context, listing, distanceUnit)

    Surface(
        shape = RoundedCornerShape(CardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.communityHikeRow(listing.id))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            CommunityRowMark(listingId = listing.id, tint = tint, lines = lines)
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = listing.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isImported) {
                Spacer(modifier = Modifier.width(8.dp))
                SavedHikeBadge(tint = tint)
            }
        }
    }
}

@Composable
private fun SavedHikeBadge(tint: Color) {
    Surface(
        shape = RoundedCornerShape(BadgeCornerRadius),
        color = tint.copy(alpha = 0.18f),
        contentColor = tint
    ) {
        Text(
            text = stringResource(R.string.community_saved_badge),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun RefreshFailureBanner(outage: CuratedTrailOutage, onRetry: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(CardCornerRadius),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.COMMUNITY_REFRESH_FAILURE)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Warning),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = outageTitle(outage),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Text(
                text = stringResource(R.string.community_refresh_failed_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            FilledTonalButton(
                onClick = onRetry,
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMinHeight)
                    .testTag(OpenHikesTestTags.COMMUNITY_TRY_AGAIN)
            ) {
                Text(text = stringResource(R.string.community_try_again))
            }
        }
    }
}

@Composable
private fun CommunityEmptyCard(
    isFiltering: Boolean,
    isZoomTooWide: Boolean,
    phase: CommunityBrowsePhase,
    failureOutage: CuratedTrailOutage?,
    onRetry: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(CardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.COMMUNITY_NEARBY_EMPTY)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            when {
                !isFiltering && isZoomTooWide -> {
                    Text(
                        text = stringResource(R.string.community_zoom_in_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.community_zoom_in_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                !isFiltering && phase == CommunityBrowsePhase.FAILED -> {
                    CommunityEmptyFailureContent(
                        outage = failureOutage ?: CuratedTrailOutage.UNAVAILABLE,
                        onRetry = onRetry
                    )
                }
                !isFiltering && (phase == CommunityBrowsePhase.LOADING || phase == CommunityBrowsePhase.REFRESHING) -> {
                    Text(
                        text = stringResource(R.string.community_loading_hikes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    Text(
                        text = stringResource(R.string.community_empty_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.community_empty_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun CommunityEmptyFailureContent(outage: CuratedTrailOutage, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = outageTitle(outage), style = MaterialTheme.typography.titleSmall)
        Text(
            text = outageSuggestion(outage),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FilledTonalButton(
            onClick = onRetry,
            modifier = Modifier
                .padding(top = 4.dp)
                .defaultMinSize(minHeight = TouchTargetMinHeight)
                .testTag(OpenHikesTestTags.COMMUNITY_TRY_AGAIN)
        ) {
            Text(text = stringResource(R.string.community_try_again))
        }
    }
}

@Composable
private fun outageTitle(outage: CuratedTrailOutage): String = when (outage) {
    CuratedTrailOutage.OFFLINE -> stringResource(R.string.community_outage_offline_title)
    CuratedTrailOutage.RATE_LIMITED -> stringResource(R.string.community_outage_rate_limited_title)
    CuratedTrailOutage.UNAVAILABLE -> stringResource(R.string.community_outage_unavailable_title)
}

@Composable
private fun outageSuggestion(outage: CuratedTrailOutage): String = when (outage) {
    CuratedTrailOutage.OFFLINE -> stringResource(R.string.community_outage_offline_suggestion)
    CuratedTrailOutage.RATE_LIMITED -> stringResource(R.string.community_outage_rate_limited_suggestion)
    CuratedTrailOutage.UNAVAILABLE -> stringResource(R.string.community_outage_unavailable_suggestion)
}
