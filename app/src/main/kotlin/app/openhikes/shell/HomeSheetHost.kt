package app.openhikes.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HomeChipTips
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.components.rememberHikeLineLookup
import app.openhikes.core.ui.components.rememberTypedText
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunityBrowseRoute
import app.openhikes.feature.community.CommunityFormatters
import app.openhikes.feature.hikes.HikeLibraryRoute
import app.openhikes.feature.map.MapSearchFailureDialog
import app.openhikes.feature.map.MapSearchResultsPane
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val HomeHorizontalPadding = 16.dp
private val HomeSectionGap = 12.dp
private val HomeChipTipGap = 4.dp
private val HomeTouchTarget = 48.dp
private val CommunityPillIconSize = 18.dp
private val CommunityNoticeCorner = 16.dp
private val CommunityPillStackGap = 8.dp
private val EmptyHomeTipsFlow: StateFlow<FirstRunTipsState> = MutableStateFlow(FirstRunTipsState.Disabled)

/**
 * Floating map controls chrome specific to community browsing (*Search This Area* pill and
 * dismissible outage/partial-coverage notice), plus what choosing and leaving community browsing
 * does outside the sheet.
 */
@Immutable
data class MapCommunityChromeState(
    val searchPill: MapCommunitySearchPillState? = null,
    val onSearchThisArea: () -> Unit = {},
    val onDismissNotice: () -> Unit = {},
    val onBrowsingSelected: () -> Unit = {},
    val onStopBrowsing: () -> Unit = {},
    val onBrowseTrailsAround: (GeoCoordinate) -> Unit = {}
)

/**
 * Root home content inside the adaptive sheet / side panel: the hiker's own library, or community
 * trails while the *Community trails* chip is on ([HomeChipsState.browsesCommunity]).
 *
 * On wide windows ([ShellHomeScope.showsInlineSearch]) it also docks the unified map search field
 * and the home chips at the top of the side panel, and lists search results (*Your Hikes*,
 * *Community Hikes*, *Maps*, fallback, and *Near Here*) in place. On compact windows the shell
 * floats both over the map instead, and [searchViewModel] must be the same instance its search
 * bar uses.
 *
 * When the window widens while the hiker is searching in the compact bar, the docked field takes
 * the search over and is focused, so its results stay on screen instead of waiting for a tap.
 *
 * The tip explaining a home chip sits beneath the chips: in the docked header on wide windows, and
 * at the top of the compact sheet while it is fully expanded and covers the map tip's spot.
 */
@Composable
internal fun HomeSheetHost(
    scope: ShellHomeScope,
    modifier: Modifier = Modifier,
    tipsStateFlow: StateFlow<FirstRunTipsState> = EmptyHomeTipsFlow,
    onDismissTip: (FirstRunTip) -> Unit = {},
    searchViewModel: HomeSearchViewModel = hiltViewModel()
) {
    var isSearchFocused by remember { mutableStateOf(false) }
    val takeOver = rememberSearchTakeOverFromTopBar(scope)
    val searchQuery = scope.searchQueryState.value
    val isSearching = scope.showsInlineSearch && isSearchFocused && searchQuery.trim().isNotEmpty()
    val searchUiState by searchViewModel.uiState.collectAsStateWithLifecycle()
    val submitQuery = { searchViewModel.submitCurrentQuery(scope) }

    // The effect runs a moment after the query it was started for, which may have moved on by then.
    LaunchedEffect(searchQuery) { searchViewModel.onQueryChanged(scope.currentSearchQuery()) }
    TakePlaceSearchAnswer(
        answerFlow = searchViewModel.placeSearchAnswer,
        onAnswered = {
            searchViewModel.onQueryChanged(scope.currentSearchQuery())
            searchViewModel.onPlaceSearchAnswered(scope.onOpenPlace)
        }
    )

    Column(modifier = modifier.fillMaxSize()) {
        if (scope.showsInlineSearch) {
            HomeDockedHeader(
                scope = scope,
                showChips = !isSearching,
                tipsStateFlow = tipsStateFlow,
                onDismissTip = onDismissTip,
                onClearSearch = { searchViewModel.clearSearch(scope) },
                onSubmitSearch = submitQuery,
                onSearchFocusChanged = { focused ->
                    isSearchFocused = focused
                    scope.onSearchFocusChanged(focused)
                    searchViewModel.onSearchFocusChanged(
                        focused = focused,
                        currentQuery = scope.searchQueryState.value,
                        isTakenOver = takeOver.isUnderWay
                    )
                },
                searchFocusRequester = takeOver.focusRequester
            )
        } else {
            ExpandedSheetChipTipSlot(scope = scope, tipsStateFlow = tipsStateFlow, onDismissTip = onDismissTip)
        }
        if (isSearching) {
            MapSearchResultsPane(
                uiState = searchUiState,
                lines = rememberHikeLineLookup(searchViewModel.rowLines.collectAsStateWithLifecycle()),
                communityLines = rememberHikeLineLookup(
                    searchViewModel.communityRowLines.collectAsStateWithLifecycle()
                ),
                onSelectHike = { searchViewModel.selectHike(it, scope) },
                onSelectCommunityListing = { searchViewModel.selectCommunityListing(it, scope) },
                onSelectPlace = { searchViewModel.selectPlace(it, scope) },
                onSubmitQuery = submitQuery,
                modifier = Modifier.weight(1f)
            )
        } else {
            HomeBrowsePane(scope = scope, modifier = Modifier.weight(1f))
        }
    }

    searchUiState.searchFailure?.let { failure ->
        MapSearchFailureDialog(failure = failure, onDismiss = searchViewModel::onDismissSearchFailure)
    }
}

/**
 * The docked search field's [focusRequester], and whether an open search is coming over from the top
 * bar right now ([isUnderWay]), so that focus reaching the field is not the hiker's tap.
 */
private class SearchTakeOver(val focusRequester: FocusRequester = FocusRequester(), var isUnderWay: Boolean = false)

/**
 * Focuses the docked search field when the window has just widened from the compact layout while a
 * search was open in the top bar. The last layout is saved, so a resize that recreates the activity
 * is recognized as well, while returning from a pushed route in the same layout is not.
 *
 * It counts as coming over from the moment the side panel is applied until the focus was asked for,
 * whether or not that moved the focus: with a hardware keyboard Android focuses the field itself as
 * soon as it is laid out, and a field asked to take the focus it already has reports no change.
 */
@Composable
private fun rememberSearchTakeOverFromTopBar(scope: ShellHomeScope): SearchTakeOver {
    val takeOver = remember { SearchTakeOver() }
    var lastShowedInlineSearch by rememberSaveable { mutableStateOf(scope.showsInlineSearch) }
    DisposableEffect(scope.showsInlineSearch) {
        val widenedIntoSidePanel = scope.showsInlineSearch && !lastShowedInlineSearch
        takeOver.isUnderWay = widenedIntoSidePanel &&
            scope.isSearchActiveState.value &&
            scope.searchQueryState.value.isNotBlank()
        onDispose {}
    }
    LaunchedEffect(scope.showsInlineSearch) {
        if (takeOver.isUnderWay) {
            // If this moves the focus, the field reports it before the call returns.
            takeOver.focusRequester.requestFocus()
            takeOver.isUnderWay = false
        }
        // Not before: a recreated activity composes this screen, drops it, and composes it again
        // before any of this runs, and the search has yet to come over to the one that stays.
        lastShowedInlineSearch = scope.showsInlineSearch
    }
    return takeOver
}

/**
 * Takes a submitted search's answer once it is there. The home screen does it for both layouts, as
 * it shows the failure dialog for both, so the place opens in the shell on screen when the answer
 * came rather than the one that was there when the hiker pressed Search. [onAnswered] brings the
 * query up to date first, so a letter typed in the same frame still counts as typing on.
 */
@Composable
private fun TakePlaceSearchAnswer(answerFlow: StateFlow<PlaceSearchAnswer?>, onAnswered: () -> Unit) {
    val currentOnAnswered by rememberUpdatedState(onAnswered)
    val answer by answerFlow.collectAsStateWithLifecycle()
    LaunchedEffect(answer) {
        if (answer != null) currentOnAnswered()
    }
}

/**
 * Submits what the field holds now. The search is marked open first: the full-screen bar says so only
 * once it has begun to open, and a search opening then would count as newer than its own submission.
 */
internal fun HomeSearchViewModel.submitCurrentQuery(scope: ShellHomeScope) {
    val query = scope.currentSearchQuery()
    if (query.isBlank()) return
    scope.onTopSearchExpandedChange(true)
    onSubmitQuery(query)
}

internal fun HomeSearchViewModel.clearSearch(scope: ShellHomeScope) {
    onClearSearch()
    scope.onClearSearch()
}

internal fun HomeSearchViewModel.selectHike(hikeId: HikeId, scope: ShellHomeScope) {
    onSelectHike(
        hikeId = hikeId,
        onClearSearch = scope.onClearSearch,
        onOpenHike = scope.onOpenHike,
        onOpenRecording = scope.onOpenRecording
    )
}

internal fun HomeSearchViewModel.selectCommunityListing(listing: CommunityListing, scope: ShellHomeScope) {
    onSelectCommunityListing(
        listing = listing,
        onOpenSavedHike = scope.onOpenHike,
        onOpenPreview = scope.onOpenCommunityPreview
    )
}

internal fun HomeSearchViewModel.selectPlace(place: MapPlaceSuggestion, scope: ShellHomeScope) {
    onSelectPlace(
        place = place,
        onUpdateSearchText = scope.onSearchQueryChange,
        onPlaceFramed = scope.onOpenPlace
    )
}

/**
 * Top of the side panel's home screen: the docked search field, then the home chips with the tip
 * that explains one of them, both hidden while search results take the panel over.
 */
@Composable
internal fun HomeDockedHeader(
    scope: ShellHomeScope,
    showChips: Boolean,
    tipsStateFlow: StateFlow<FirstRunTipsState>,
    onDismissTip: (FirstRunTip) -> Unit,
    onClearSearch: () -> Unit,
    onSubmitSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    searchFocusRequester: FocusRequester
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HomeHorizontalPadding)
    ) {
        DockedSearchField(
            searchText = { scope.searchQueryState.value.let { scope.currentSearchQuery() } },
            onSearchQueryChange = scope.onSearchQueryChange,
            onClearSearch = onClearSearch,
            onSubmitSearch = onSubmitSearch,
            onSearchFocusChanged = onSearchFocusChanged,
            onOpenSettings = scope.onOpenSettings,
            searchFocusRequester = searchFocusRequester
        )
        if (showChips) {
            HomeChipRow(chips = scope.chips, floatsOverMap = false)
            HomeChipTipSlot(
                tipsStateFlow = tipsStateFlow,
                showsCommunityChip = scope.chips.showsCommunityChip,
                onDismissTip = onDismissTip
            )
        }
        Spacer(modifier = Modifier.height(HomeSectionGap))
    }
}

/**
 * Isolated leaf showing the first-run tip that explains a home chip directly beneath the chip row,
 * so a tip appearing or being dismissed never recomposes the panel around it.
 */
@Composable
private fun HomeChipTipSlot(
    tipsStateFlow: StateFlow<FirstRunTipsState>,
    showsCommunityChip: Boolean,
    onDismissTip: (FirstRunTip) -> Unit,
    modifier: Modifier = Modifier,
    bottomGap: Dp = 0.dp
) {
    val tipsState by tipsStateFlow.collectAsStateWithLifecycle()
    val tip = HomeChipTips.dueTip(
        dueMainTip = tipsState.currentMainTip,
        creationTipsAreWanted = tipsState.audience.wantsTips,
        isCommunityChipOffered = showsCommunityChip
    ) ?: return
    FirstRunTipCard(
        tip = tip,
        onDismiss = { onDismissTip(tip) },
        modifier = modifier.padding(top = HomeChipTipGap, bottom = bottomGap)
    )
}

/**
 * Isolated leaf showing the home-chip tip at the top of the compact sheet while it is fully
 * expanded. That sheet stops just beneath the floating chips and covers the spot the tip has over
 * the map, so the tip moves in here rather than disappearing until the sheet is lowered. It reads
 * the sheet's detent itself, so raising or lowering the sheet never recomposes the list below.
 */
@Composable
private fun ExpandedSheetChipTipSlot(
    scope: ShellHomeScope,
    tipsStateFlow: StateFlow<FirstRunTipsState>,
    onDismissTip: (FirstRunTip) -> Unit
) {
    val showsInSheet = HomeChipTips.showsInSheet(
        chipsDockInSidePanel = scope.showsInlineSearch,
        isSheetCoveringMap = scope.isSheetCoveringMapState.value
    )
    if (!showsInSheet) return
    HomeChipTipSlot(
        tipsStateFlow = tipsStateFlow,
        showsCommunityChip = scope.chips.showsCommunityChip,
        onDismissTip = onDismissTip,
        modifier = Modifier.padding(horizontal = HomeHorizontalPadding),
        bottomGap = HomeSectionGap
    )
}

@Composable
private fun HomeBrowsePane(scope: ShellHomeScope, modifier: Modifier = Modifier) {
    if (scope.chips.browsesCommunity) {
        CommunityBrowseRoute(
            onOpenPreview = scope.onOpenCommunityPreview,
            onOpenSavedHike = scope.onOpenHike,
            onOpenRecording = scope.onOpenRecording,
            headerAction = scope.weatherChip,
            modifier = modifier
        )
    } else {
        HikeLibraryRoute(
            importRequested = scope.chips.importRequested,
            onImportRequestConsumed = scope.chips.onImportRequestConsumed,
            searchQuery = "",
            onSearchQueryChange = scope.onSearchQueryChange,
            onClearSearch = scope.onClearSearch,
            onSearchFocusChanged = scope.onSearchFocusChanged,
            onOpenSettings = scope.onOpenSettings,
            onOpenTotals = scope.onOpenTotals,
            headerAction = scope.weatherChip,
            onOpenHike = scope.onOpenHike,
            onOpenWalk = scope.onOpenWalk,
            onHikeDeleted = scope.onHikeDeleted,
            showSearchHeader = false,
            modifier = modifier
        )
    }
}

@Composable
private fun DockedSearchField(
    searchText: () -> String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSubmitSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    searchFocusRequester: FocusRequester
) {
    val typed = rememberTypedText(ownerText = searchText, onTextChange = onSearchQueryChange)
    Surface(
        color = MaterialTheme.colorScheme.mapControlSurface,
        shape = CircleShape,
        shadowElevation = 2.dp
    ) {
        TextField(
            state = typed.state,
            inputTransformation = typed.report,
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Search
            ),
            onKeyboardAction = { onSubmitSearch() },
            placeholder = { SearchPlaceholder() },
            leadingIcon = { Icon(painter = painterResource(OpenHikesIcons.Search), contentDescription = null) },
            trailingIcon = {
                HomeSearchActions(
                    showClear = !typed.isEmpty,
                    onClear = {
                        typed.clear()
                        onClearSearch()
                    },
                    onOpenSettings = onOpenSettings
                )
            },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(searchFocusRequester)
                .onFocusChanged { focusState -> onSearchFocusChanged(focusState.isFocused) }
                .testTag(OpenHikesTestTags.MAP_SEARCH)
                .compactSearchField()
        )
    }
}

@Composable
internal fun CommunitySearchPillOverlay(chrome: MapCommunityChromeState, topStartPadding: Dp, topPadding: Dp) {
    val pill = chrome.searchPill?.takeIf { it.isVisible } ?: return
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = topStartPadding, top = topPadding, end = MapTrailingControlsClearance)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CommunityPillStackGap)
        ) {
            FilledTonalButton(
                onClick = chrome.onSearchThisArea,
                enabled = pill.isEnabled && !pill.isSearching,
                shape = CircleShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = HomeTouchTarget)
                    .testTag(OpenHikesTestTags.COMMUNITY_SEARCH_THIS_AREA)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Search),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .size(CommunityPillIconSize)
                )
                Text(
                    text = stringResource(
                        if (pill.isSearching) R.string.map_search_area_searching else R.string.map_search_area_label
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            pill.notice?.let { notice ->
                CommunityCuratedNoticeBanner(notice = notice, onDismiss = chrome.onDismissNotice)
            }
        }
    }
}

@Composable
private fun CommunityCuratedNoticeBanner(notice: app.openhikes.core.model.CuratedTrailNotice, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val containerColor = if (notice.isWarning) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.mapControlSurface
    }
    val contentColor = if (notice.isWarning) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(CommunityNoticeCorner),
        shadowElevation = 2.dp,
        modifier = Modifier.testTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
        ) {
            // Every notice is one short fixed sentence, so it wraps whole rather than losing its
            // "try again" at large text sizes.
            Text(
                text = CommunityFormatters.formatNotice(context, notice),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f, fill = false)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = HomeTouchTarget, minHeight = HomeTouchTarget)
                    .testTag(OpenHikesTestTags.COMMUNITY_CURATED_NOTICE_DISMISS)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Close),
                    contentDescription = stringResource(R.string.community_notice_dismiss_description),
                    modifier = Modifier.size(CommunityPillIconSize)
                )
            }
        }
    }
}
