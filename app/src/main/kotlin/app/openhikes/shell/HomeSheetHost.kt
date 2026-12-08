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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.map.MapCommunitySearchPillState
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.FirstRunTipsState
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunityBrowseRoute
import app.openhikes.feature.community.CommunityFormatters
import app.openhikes.feature.hikes.HikeLibraryRoute
import app.openhikes.feature.map.MapSearchFailureDialog
import app.openhikes.feature.map.MapSearchResultsPane
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val HomeHorizontalPadding = 16.dp
private val HomeChromeGap = 10.dp
private val HomeSectionGap = 12.dp
private val HomeTouchTarget = 48.dp
private val CommunityPillIconSize = 18.dp
private val CommunityNoticeCorner = 16.dp
private val CommunityPillStackGap = 8.dp
private val CommunityNoticeEndClearance = 76.dp
private val EmptyHomeTipsFlow: StateFlow<FirstRunTipsState> = MutableStateFlow(FirstRunTipsState.Disabled)

private enum class HomeSheetTab {
    MY_HIKES,
    COMMUNITY
}

/**
 * Floating map controls chrome specific to the Community tab (*Search This Area* pill and
 * dismissible outage/partial-coverage notice).
 */
@Immutable
data class MapCommunityChromeState(
    val searchPill: MapCommunitySearchPillState? = null,
    val onSearchThisArea: () -> Unit = {},
    val onDismissNotice: () -> Unit = {}
)

/**
 * Root home content inside the adaptive sheet / side panel: the Material 3 Expressive *My Hikes* /
 * *Community* segmented picker and the active list pane.
 *
 * On wide windows ([ShellHomeScope.showsInlineSearch]) it also docks the unified map search field
 * at the top of the side panel and lists its results (*Your Hikes*, *Community Hikes*, *Maps*,
 * fallback, and *Near Here*) in place. On compact windows the shell's top search bar owns both,
 * and [searchViewModel] must be the same instance that bar uses.
 *
 * When the window widens while the hiker is searching in the compact bar, the docked field takes
 * the search over and is focused, so its results stay on screen instead of waiting for a tap.
 */
@Composable
internal fun HomeSheetHost(
    scope: ShellHomeScope,
    launchConfig: LaunchConfig,
    onStopCommunityBrowsing: () -> Unit,
    modifier: Modifier = Modifier,
    tipsStateFlow: StateFlow<FirstRunTipsState> = EmptyHomeTipsFlow,
    onSelectCommunityTab: () -> Unit = {},
    onDismissCommunityTabTip: () -> Unit = {},
    searchViewModel: HomeSearchViewModel = hiltViewModel()
) {
    val showCommunityTab = !launchConfig.isUiTesting || launchConfig.communityScenarioName != null
    var selectedTab by rememberSaveable { mutableStateOf(HomeSheetTab.MY_HIKES) }
    var isSearchFocused by remember { mutableStateOf(false) }
    val searchFocusRequester = rememberSearchTakeOverFromTopBar(scope)
    val searchQuery = scope.searchQueryState.value
    val isSearching = scope.showsInlineSearch && isSearchFocused && searchQuery.trim().isNotEmpty()
    val searchUiState by searchViewModel.uiState.collectAsStateWithLifecycle()
    val submitQuery = { searchViewModel.submitCurrentQuery(scope) }

    LaunchedEffect(searchQuery) { searchViewModel.onQueryChanged(searchQuery) }

    Column(modifier = modifier.fillMaxSize()) {
        HomeSearchHeaderColumn(
            searchQuery = searchQuery,
            showSearchRow = scope.showsInlineSearch,
            showTabPicker = showCommunityTab && !isSearching,
            selectedTab = selectedTab,
            tipsStateFlow = tipsStateFlow,
            onDismissCommunityTabTip = onDismissCommunityTabTip,
            onSelectTab = { next ->
                if (next == HomeSheetTab.MY_HIKES && selectedTab == HomeSheetTab.COMMUNITY) {
                    onStopCommunityBrowsing()
                } else if (next == HomeSheetTab.COMMUNITY) {
                    onSelectCommunityTab()
                }
                selectedTab = next
            },
            onSearchQueryChange = scope.onSearchQueryChange,
            onClearSearch = { searchViewModel.clearSearch(scope) },
            onSubmitSearch = submitQuery,
            onSearchFocusChanged = { focused ->
                isSearchFocused = focused
                scope.onSearchFocusChanged(focused)
                searchViewModel.onSearchFocusChanged(focused, scope.searchQueryState.value)
            },
            onOpenSettings = scope.onOpenSettings,
            searchFocusRequester = searchFocusRequester
        )
        if (isSearching) {
            MapSearchResultsPane(
                uiState = searchUiState,
                onSelectHike = { searchViewModel.selectHike(it, scope) },
                onSelectCommunityListing = { searchViewModel.selectCommunityListing(it, scope) },
                onSelectPlace = { searchViewModel.selectPlace(it, scope) },
                onSubmitQuery = submitQuery,
                modifier = Modifier.weight(1f)
            )
        } else {
            HomeBrowseTabPane(
                selectedTab = if (showCommunityTab) selectedTab else HomeSheetTab.MY_HIKES,
                scope = scope,
                modifier = Modifier.weight(1f)
            )
        }
    }

    searchUiState.searchFailure?.let { failure ->
        MapSearchFailureDialog(failure = failure, onDismiss = searchViewModel::onDismissSearchFailure)
    }
}

/**
 * Returns the docked search field's [FocusRequester], and focuses that field when the window has
 * just widened from the compact layout while a search was open in the top bar. The last layout is
 * saved, so a resize that recreates the activity is recognized as well, while returning from a
 * pushed route in the same layout is not.
 */
@Composable
private fun rememberSearchTakeOverFromTopBar(scope: ShellHomeScope): FocusRequester {
    val searchFocusRequester = remember { FocusRequester() }
    var lastShowedInlineSearch by rememberSaveable { mutableStateOf(scope.showsInlineSearch) }
    LaunchedEffect(scope.showsInlineSearch) {
        val widenedIntoSidePanel = scope.showsInlineSearch && !lastShowedInlineSearch
        lastShowedInlineSearch = scope.showsInlineSearch
        if (widenedIntoSidePanel && scope.isSearchActiveState.value && scope.searchQueryState.value.isNotBlank()) {
            searchFocusRequester.requestFocus()
        }
    }
    return searchFocusRequester
}

internal fun HomeSearchViewModel.submitCurrentQuery(scope: ShellHomeScope) {
    onSubmitQuery(query = scope.searchQueryState.value, onPlaceFramed = scope.onRevealMapForSearch)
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
        onPlaceFramed = scope.onRevealMapForSearch
    )
}

@Composable
private fun HomeSearchHeaderColumn(
    searchQuery: String,
    showSearchRow: Boolean,
    showTabPicker: Boolean,
    selectedTab: HomeSheetTab,
    tipsStateFlow: StateFlow<FirstRunTipsState>,
    onDismissCommunityTabTip: () -> Unit,
    onSelectTab: (HomeSheetTab) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSubmitSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    searchFocusRequester: FocusRequester
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HomeHorizontalPadding)
    ) {
        if (showSearchRow) {
            HomeSearchAndSettingsRow(
                searchQuery = searchQuery,
                onSearchQueryChange = onSearchQueryChange,
                onClearSearch = onClearSearch,
                onSubmitSearch = onSubmitSearch,
                onSearchFocusChanged = onSearchFocusChanged,
                onOpenSettings = onOpenSettings,
                searchFocusRequester = searchFocusRequester
            )
            Spacer(modifier = Modifier.height(HomeSectionGap))
        }
        if (showTabPicker) {
            HomeTabPicker(selectedTab = selectedTab, onSelectTab = onSelectTab)
            CommunityTabTipSlot(
                tipsStateFlow = tipsStateFlow,
                onDismiss = onDismissCommunityTabTip
            )
            Spacer(modifier = Modifier.height(HomeSectionGap))
        }
    }
}

@Composable
private fun CommunityTabTipSlot(tipsStateFlow: StateFlow<FirstRunTipsState>, onDismiss: () -> Unit) {
    val tipsState by tipsStateFlow.collectAsStateWithLifecycle()
    if (tipsState.currentMainTip != FirstRunTip.COMMUNITY_TAB) return
    Spacer(modifier = Modifier.height(HomeSectionGap))
    FirstRunTipCard(
        tip = FirstRunTip.COMMUNITY_TAB,
        onDismiss = onDismiss
    )
}

@Composable
private fun HomeBrowseTabPane(selectedTab: HomeSheetTab, scope: ShellHomeScope, modifier: Modifier = Modifier) {
    when (selectedTab) {
        HomeSheetTab.MY_HIKES -> HikeLibraryRoute(
            searchQuery = "",
            onSearchQueryChange = scope.onSearchQueryChange,
            onClearSearch = scope.onClearSearch,
            onSearchFocusChanged = scope.onSearchFocusChanged,
            onOpenSettings = scope.onOpenSettings,
            onOpenTotals = scope.onOpenTotals,
            onOpenHike = scope.onOpenHike,
            onHikeDeleted = scope.onHikeDeleted,
            showSearchHeader = false,
            modifier = modifier
        )
        HomeSheetTab.COMMUNITY -> CommunityBrowseRoute(
            searchQuery = "",
            onOpenPreview = scope.onOpenCommunityPreview,
            onOpenSavedHike = scope.onOpenHike,
            onOpenRecording = scope.onOpenRecording,
            modifier = modifier
        )
    }
}

@Composable
private fun HomeTabPicker(selectedTab: HomeSheetTab, onSelectTab: (HomeSheetTab) -> Unit) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.HIKE_LIST_PICKER)
    ) {
        SegmentedButton(
            selected = selectedTab == HomeSheetTab.MY_HIKES,
            onClick = { onSelectTab(HomeSheetTab.MY_HIKES) },
            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            modifier = Modifier
                .defaultMinSize(minHeight = HomeTouchTarget)
                .testTag(OpenHikesTestTags.HIKE_LIST_TAB_MINE)
        ) {
            Text(
                text = stringResource(R.string.home_tab_my_hikes),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        SegmentedButton(
            selected = selectedTab == HomeSheetTab.COMMUNITY,
            onClick = { onSelectTab(HomeSheetTab.COMMUNITY) },
            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            modifier = Modifier
                .defaultMinSize(minHeight = HomeTouchTarget)
                .testTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY)
        ) {
            Text(
                text = stringResource(R.string.home_tab_community),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun HomeSearchAndSettingsRow(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSubmitSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    searchFocusRequester: FocusRequester
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HomeChromeGap)
    ) {
        HomeSearchField(
            searchQuery = searchQuery,
            onSearchQueryChange = onSearchQueryChange,
            onClearSearch = onClearSearch,
            onSubmitSearch = onSubmitSearch,
            onSearchFocusChanged = onSearchFocusChanged,
            searchFocusRequester = searchFocusRequester,
            modifier = Modifier.weight(1f)
        )
        FilledTonalIconButton(
            onClick = onOpenSettings,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            modifier = Modifier
                .defaultMinSize(minWidth = HomeTouchTarget, minHeight = HomeTouchTarget)
                .testTag(OpenHikesTestTags.SETTINGS_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Settings),
                contentDescription = stringResource(R.string.home_settings_description)
            )
        }
    }
}

@Composable
private fun HomeSearchField(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSubmitSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    searchFocusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = CircleShape,
        modifier = modifier
    ) {
        TextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Search
            ),
            keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
            placeholder = {
                Text(
                    text = stringResource(R.string.home_search_placeholder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = { Icon(painter = painterResource(OpenHikesIcons.Search), contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = onClearSearch,
                        modifier = Modifier
                            .defaultMinSize(minWidth = HomeTouchTarget, minHeight = HomeTouchTarget)
                            .testTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON)
                    ) {
                        Icon(
                            painter = painterResource(OpenHikesIcons.Close),
                            contentDescription = stringResource(R.string.home_search_clear_description)
                        )
                    }
                }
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
            .padding(start = topStartPadding, top = topPadding, end = CommunityNoticeEndClearance)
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
        MaterialTheme.colorScheme.surfaceContainerHigh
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
            Text(
                text = CommunityFormatters.formatNotice(context, notice),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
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
