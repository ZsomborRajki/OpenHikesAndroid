package app.openhikes.feature.community

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import app.openhikes.core.ui.components.RowMoveButtons
import app.openhikes.core.ui.components.RowReorderMenu
import app.openhikes.core.ui.components.rememberHikeLineLookup
import app.openhikes.core.ui.components.rowMoveAccessibilityActions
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

/**
 * Stateful Community browse pane embedded inside the root sheet/side panel when the *Community*
 * segment is active. It comes and goes with the layout and with the search results that take its
 * place, so it never touches the title search: that is the shell's alone to start and to clear.
 */
@Composable
fun CommunityBrowseRoute(
    onOpenPreview: (String) -> Unit,
    onOpenSavedHike: (HikeId) -> Unit,
    onOpenRecording: () -> Unit,
    modifier: Modifier = Modifier,
    headerAction: @Composable () -> Unit = {},
    viewModel: CommunityBrowseViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Collected here and handed down unread: only each row's tile reads it.
    val lines = rememberHikeLineLookup(viewModel.rowLines.collectAsStateWithLifecycle())

    LaunchedEffect(Unit) {
        viewModel.onStartBrowsing()
    }

    CommunityBrowseScreen(
        uiState = uiState,
        searchQuery = "",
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
        lines = lines,
        onEnterReorderMode = viewModel::onEnterReorderMode,
        onExitReorderMode = viewModel::onExitReorderMode,
        onMoveListing = viewModel::onMoveListing,
        headerAction = headerAction
    )
}

/**
 * Stateless Material 3 Expressive Community browse list shared across runtime, tests, and
 * screenshot suites.
 *
 * The nearby list can be put in the hiker's own order, the way My Hikes can: *Reorder List* in the
 * header or a long press on a row shows Move up and Move down on every row (and as accessibility
 * actions on it), and *Done* or Back puts the controls away. The order is the session store's
 * ([CommunitySessionStore.handOrder]); a typed title search lists its matches as found, so it puts
 * the controls away too. The walk or recording under way stays pinned above the rows, out of reach
 * of a move.
 */
@Suppress("LongParameterList")
@Composable
fun CommunityBrowseScreen(
    uiState: CommunityBrowseUiState,
    searchQuery: String,
    onSelectListing: (CommunityListing) -> Unit,
    onOpenActiveHike: (ActiveCommunityHikeBanner) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    lines: HikeLineLookup<String> = HikeLineLookup.None,
    onEnterReorderMode: () -> Unit = {},
    onExitReorderMode: () -> Unit = {},
    onMoveListing: (listingId: String, offset: Int) -> Unit = { _, _ -> },
    headerAction: @Composable () -> Unit = {}
) {
    val isFiltering = searchQuery.isNotBlank()
    val displayedListings = if (isFiltering) uiState.matchingListings else uiState.listings
    val isReordering = uiState.isReordering && !isFiltering
    val canReorder = !isFiltering && uiState.listings.size > 1
    ReorderModeExits(isReordering = uiState.isReordering, isFiltering = isFiltering, onExit = onExitReorderMode)
    val reorderList = rememberReorderListState(displayedListings, isReordering, onMoveListing)
    LazyColumn(
        state = reorderList.listState,
        contentPadding = PaddingValues(
            start = HorizontalPadding,
            end = HorizontalPadding,
            top = 4.dp,
            bottom = ListBottomPadding
        ),
        verticalArrangement = Arrangement.spacedBy(ContentSpacing),
        modifier = modifier.fillMaxSize()
    ) {
        // First, so the title and what it carries are in sight at the sheet's lowest height too.
        item(key = "community-section-header") {
            CommunitySectionHeader(
                areaName = uiState.areaName,
                isLoading = uiState.phase == CommunityBrowsePhase.LOADING ||
                    uiState.phase == CommunityBrowsePhase.REFRESHING,
                reorderControl = HeaderReorderControl.of(isReordering = isReordering, canReorder = canReorder),
                onEnterReorderMode = onEnterReorderMode,
                onExitReorderMode = onExitReorderMode,
                trailingAction = headerAction
            )
        }
        communityBannerItems(
            uiState = uiState,
            showsRefreshFailure = !isFiltering &&
                uiState.phase == CommunityBrowsePhase.FAILED &&
                displayedListings.isNotEmpty(),
            onOpenActiveHike = onOpenActiveHike,
            onRetry = onRetry
        )
        communityListingItems(
            uiState = uiState,
            displayedListings = displayedListings,
            isFiltering = isFiltering,
            reorder = RowReorder(isReordering, canReorder, onEnterReorderMode, reorderList.onMoveRow),
            lines = lines,
            onSelectListing = onSelectListing,
            onRetry = onRetry
        )
        communityFooterItems(
            showZoomFooter = !isFiltering && uiState.isZoomTooWide && displayedListings.isNotEmpty(),
            showOsmCredit = if (isFiltering) uiState.hasCuratedMatches else uiState.hasCuratedListings
        )
    }
}

/** The walk or recording under way, and why the list could not be refreshed. */
private fun androidx.compose.foundation.lazy.LazyListScope.communityBannerItems(
    uiState: CommunityBrowseUiState,
    showsRefreshFailure: Boolean,
    onOpenActiveHike: (ActiveCommunityHikeBanner) -> Unit,
    onRetry: () -> Unit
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
    if (showsRefreshFailure) {
        item(key = "community-refresh-failure") {
            RefreshFailureBanner(
                outage = uiState.failureOutage ?: CuratedTrailOutage.UNAVAILABLE,
                onRetry = onRetry
            )
        }
    }
}

@Suppress("LongParameterList")
private fun androidx.compose.foundation.lazy.LazyListScope.communityListingItems(
    uiState: CommunityBrowseUiState,
    displayedListings: List<CommunityListing>,
    isFiltering: Boolean,
    reorder: RowReorder,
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
        // Read here so a row's moves hold it alone, not [reorder], which each run of the list builds.
        val onMoveListing = reorder.onMoveListing
        itemsIndexed(items = displayedListings, key = { _, listing -> listing.id }) { index, listing ->
            CommunityHikeRow(
                listing = listing,
                distanceUnit = uiState.distanceUnit,
                isImported = listing.id in uiState.importedHikesByListingId,
                onClick = { onSelectListing(listing) },
                lines = lines,
                isReordering = reorder.isReordering,
                canMoveUp = reorder.isReordering && index > 0,
                canMoveDown = reorder.isReordering && index < displayedListings.lastIndex,
                onMoveUp = { onMoveListing(listing.id, -1) },
                onMoveDown = { onMoveListing(listing.id, 1) },
                onRequestReorder = if (reorder.canReorder) reorder.onEnterReorderMode else null,
                reorderPosition = if (reorder.isReordering) {
                    stringResource(R.string.community_row_position, index + 1, displayedListings.size)
                } else {
                    null
                }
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
private fun CommunitySectionHeader(
    areaName: String?,
    isLoading: Boolean,
    reorderControl: HeaderReorderControl,
    onEnterReorderMode: () -> Unit,
    onExitReorderMode: () -> Unit,
    trailingAction: @Composable () -> Unit
) {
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
            .padding(start = 4.dp, top = 2.dp, bottom = 2.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = headingText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { heading() }
            )
            if (isLoading) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(SpinnerSize)
                )
            }
        }
        HeaderReorderAction(
            control = reorderControl,
            onEnterReorderMode = onEnterReorderMode,
            onExitReorderMode = onExitReorderMode
        )
        trailingAction()
    }
}

/**
 * One nearby or matching listing. While [isReordering], a tap no longer opens the listing: the row
 * carries Move up and Move down buttons at its trailing edge and the same moves as accessibility
 * actions, as a My Hikes row does, and states [reorderPosition] (where it stands in the list) to
 * TalkBack. [onRequestReorder], when given, is offered on a long press.
 */
@OptIn(ExperimentalFoundationApi::class)
@Suppress("LongParameterList", "LongMethod")
@Composable
fun CommunityHikeRow(
    listing: CommunityListing,
    distanceUnit: DistanceUnit,
    isImported: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    lines: HikeLineLookup<String> = HikeLineLookup.None,
    isReordering: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onRequestReorder: (() -> Unit)? = null,
    reorderPosition: String? = null
) {
    val context = LocalContext.current
    val tint = parseHexColorOrDefault(listing.tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val subtitle = CommunityFormatters.formatListingSubtitle(context, listing, distanceUnit)
    var showReorderMenu by remember { mutableStateOf(false) }
    val moveUpLabel = stringResource(app.openhikes.core.ui.R.string.hike_row_move_up_description, listing.title)
    val moveDownLabel = stringResource(app.openhikes.core.ui.R.string.hike_row_move_down_description, listing.title)
    val interaction = if (isReordering) {
        Modifier
    } else {
        Modifier.combinedClickable(
            role = Role.Button,
            onClick = onClick,
            onLongClick = onRequestReorder?.let { { showReorderMenu = true } }
        )
    }

    Surface(
        shape = RoundedCornerShape(CardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .then(interaction)
            .semantics(mergeDescendants = true) {
                if (isReordering) {
                    // Read after the title, and again by TalkBack whenever a move changes it, so
                    // the hiker hears where the row landed without leaving it.
                    reorderPosition?.let { stateDescription = it }
                    val actions = rowMoveAccessibilityActions(
                        moveUpLabel = moveUpLabel,
                        moveDownLabel = moveDownLabel,
                        canMoveUp = canMoveUp,
                        canMoveDown = canMoveDown,
                        onMoveUp = onMoveUp,
                        onMoveDown = onMoveDown
                    )
                    if (actions.isNotEmpty()) customActions = actions
                }
            }
            .testTag(OpenHikesTestTags.communityHikeRow(listing.id))
    ) {
        if (onRequestReorder != null) {
            RowReorderMenu(
                expanded = showReorderMenu,
                label = stringResource(R.string.community_reorder_action),
                onDismiss = { showReorderMenu = false },
                onReorder = {
                    showReorderMenu = false
                    onRequestReorder()
                }
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(
                start = 14.dp,
                end = if (isReordering) 4.dp else 14.dp,
                top = 12.dp,
                bottom = 12.dp
            )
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
            // Put away while reordering: the row cannot be opened then, and its title needs the room
            // the move buttons take at large font sizes.
            if (isImported && !isReordering) {
                Spacer(modifier = Modifier.width(8.dp))
                SavedHikeBadge(tint = tint)
            }
            if (isReordering) {
                RowMoveButtons(
                    title = listing.title,
                    canMoveUp = canMoveUp,
                    canMoveDown = canMoveDown,
                    onMoveUp = onMoveUp,
                    onMoveDown = onMoveDown,
                    moveUpTestTag = OpenHikesTestTags.communityRowMoveUp(listing.id),
                    moveDownTestTag = OpenHikesTestTags.communityRowMoveDown(listing.id),
                    modifier = Modifier.padding(start = 4.dp)
                )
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
                modifier = Modifier.testTag(OpenHikesTestTags.COMMUNITY_TRY_AGAIN)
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
                .testTag(OpenHikesTestTags.COMMUNITY_TRY_AGAIN)
        ) {
            Text(text = stringResource(R.string.community_try_again))
        }
    }
}

@Composable
private fun outageTitle(outage: CuratedTrailOutage): String = when (outage) {
    CuratedTrailOutage.OFFLINE -> stringResource(R.string.community_outage_offline_title)
    CuratedTrailOutage.DATA_SAVER -> stringResource(R.string.community_outage_data_saver_title)
    CuratedTrailOutage.RATE_LIMITED -> stringResource(R.string.community_outage_rate_limited_title)
    CuratedTrailOutage.UNAVAILABLE -> stringResource(R.string.community_outage_unavailable_title)
}

@Composable
private fun outageSuggestion(outage: CuratedTrailOutage): String = when (outage) {
    CuratedTrailOutage.OFFLINE -> stringResource(R.string.community_outage_offline_suggestion)
    CuratedTrailOutage.DATA_SAVER -> stringResource(R.string.community_outage_data_saver_suggestion)
    CuratedTrailOutage.RATE_LIMITED -> stringResource(R.string.community_outage_rate_limited_suggestion)
    CuratedTrailOutage.UNAVAILABLE -> stringResource(R.string.community_outage_unavailable_suggestion)
}
