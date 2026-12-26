package app.openhikes.feature.offlinemaps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.OfflineCountryEntry
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.model.OfflineDirectoryItem
import app.openhikes.core.model.OfflineDirectorySection
import app.openhikes.core.model.OfflineDirectorySectionKind
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.collectAsCurrentValue
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val HorizontalPadding = 16.dp
private val ItemSpacing = 10.dp
private val ListBottomPadding = 24.dp

/**
 * Stateful Offline Maps route scoped to [overMap] via assisted Hilt ViewModel injection.
 */
@Composable
fun OfflineMapsRoute(
    overMap: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: OfflineMapsViewModel = hiltViewModel<OfflineMapsViewModel, OfflineMapsViewModel.Factory>(
        key = "offline-maps-$overMap"
    ) { factory ->
        factory.create(overMap)
    }
) {
    InteractionHapticsEffect(viewModel.countryHaptics)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val searchText = viewModel.searchQuery.collectAsCurrentValue()

    OfflineMapsScreen(
        uiState = uiState,
        searchText = searchText,
        navigation = if (overMap) SheetHeaderNavigation.CLOSE else SheetHeaderNavigation.BACK,
        onBack = onBack,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onClearSearch = { viewModel.onSearchQueryChange("") },
        onSortChange = viewModel::onSortChange,
        onToggleGroup = viewModel::onToggleGroup,
        onSelectCountry = { countryId ->
            focusManager.clearFocus(force = true)
            viewModel.onSelectCountry(countryId)
        },
        onSetIncludesDetail = viewModel::onSetIncludesDetail,
        onSetIncludesElevation = viewModel::onSetIncludesElevation,
        onUseOpenHikesMap = viewModel::onUseOpenHikesMap,
        onDownload = viewModel::onDownload,
        onRetry = viewModel::onRetry,
        onRepair = viewModel::onRepair,
        onCancel = viewModel::onCancel,
        onDelete = viewModel::onDelete,
        onExtend = viewModel::onExtend,
        onTrim = viewModel::onTrim,
        onRefresh = viewModel::onRefresh,
        modifier = modifier,
        onRetryFailedOptions = viewModel::onRetryFailedOptions,
        onDismissFailedOptions = viewModel::onDismissFailedOptions,
        onRetryFailedRemovals = viewModel::onRetryFailedRemovals,
        onDismissFailedRemovals = viewModel::onDismissFailedRemovals
    )
}

/**
 * Stateless Material 3 Expressive Offline Maps screen used by runtime, previews, and tests.
 * [searchText] reads the search as [onSearchQueryChange] left it, ahead of the list in [uiState].
 */
@Composable
fun OfflineMapsScreen(
    uiState: OfflineMapsUiState,
    onBack: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSortChange: (OfflineCountrySort) -> Unit,
    onToggleGroup: (String) -> Unit,
    onSelectCountry: (String) -> Unit,
    onSetIncludesDetail: (Boolean) -> Unit,
    onSetIncludesElevation: (Boolean) -> Unit,
    onUseOpenHikesMap: () -> Unit,
    onDownload: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRepair: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String) -> Unit,
    onExtend: (String) -> Unit,
    onTrim: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    searchText: () -> String = { uiState.searchQuery },
    navigation: SheetHeaderNavigation = SheetHeaderNavigation.CLOSE,
    onSearchFocusChanged: (Boolean) -> Unit = {},
    onRetryFailedOptions: () -> Unit = {},
    onDismissFailedOptions: () -> Unit = {},
    onRetryFailedRemovals: () -> Unit = {},
    onDismissFailedRemovals: () -> Unit = {}
) {
    // A notice that comes or goes while a finger is on the screen would push the list under it,
    // so it waits for the finger to lift.
    val fingersDown = remember { mutableStateOf(false) }
    val failedOptions = heldWhileTouched(uiState.failedOptions, fingersDown)
    val failedRemovals = heldWhileTouched(uiState.failedRemovals, fingersDown)
    Column(modifier = modifier.fillMaxSize().watchFingers(fingersDown)) {
        OfflineMapsTopBar(onBack = onBack, navigation = navigation)

        if (uiState.showsSearchAndSortBar) {
            OfflineMapsSearchAndSortBar(
                searchQuery = uiState.searchQuery,
                searchText = searchText,
                sort = uiState.sort,
                availableSorts = uiState.availableSorts,
                onSearchQueryChange = onSearchQueryChange,
                onClearSearch = onClearSearch,
                onSearchFocusChanged = onSearchFocusChanged,
                onSortChange = onSortChange,
                modifier = Modifier.padding(horizontal = HorizontalPadding, vertical = 4.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        // Above the list rather than in it, so the hiker sees it however little of the list shows.
        // One notice for every failure, so the list keeps its room however many there are.
        if (failedOptions.isNotEmpty() || failedRemovals.isNotEmpty()) {
            OfflineMapsActionFailureBanner(
                message = actionFailureMessage(failedOptions, failedRemovals),
                onRetry = {
                    if (failedOptions.isNotEmpty()) onRetryFailedOptions()
                    if (failedRemovals.isNotEmpty()) onRetryFailedRemovals()
                },
                onDismiss = {
                    if (failedOptions.isNotEmpty()) onDismissFailedOptions()
                    if (failedRemovals.isNotEmpty()) onDismissFailedRemovals()
                },
                modifier = Modifier.padding(start = HorizontalPadding, end = HorizontalPadding, bottom = ItemSpacing)
            )
        }

        OfflineMapsBody(
            uiState = uiState,
            onToggleGroup = onToggleGroup,
            onSelectCountry = onSelectCountry,
            onSetIncludesDetail = onSetIncludesDetail,
            onSetIncludesElevation = onSetIncludesElevation,
            onUseOpenHikesMap = onUseOpenHikesMap,
            onDownload = onDownload,
            onRetry = onRetry,
            onRepair = onRepair,
            onCancel = onCancel,
            onDelete = onDelete,
            onExtend = onExtend,
            onTrim = onTrim,
            onRefresh = onRefresh,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun OfflineMapsBody(
    uiState: OfflineMapsUiState,
    onToggleGroup: (String) -> Unit,
    onSelectCountry: (String) -> Unit,
    onSetIncludesDetail: (Boolean) -> Unit,
    onSetIncludesElevation: (Boolean) -> Unit,
    onUseOpenHikesMap: () -> Unit,
    onDownload: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRepair: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String) -> Unit,
    onExtend: (String) -> Unit,
    onTrim: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (uiState.showsCountriesList) {
        OfflineCountriesLazyList(
            uiState = uiState,
            onToggleGroup = onToggleGroup,
            onSelectCountry = onSelectCountry,
            onSetIncludesDetail = onSetIncludesDetail,
            onSetIncludesElevation = onSetIncludesElevation,
            onUseOpenHikesMap = onUseOpenHikesMap,
            onDownload = onDownload,
            onRetry = onRetry,
            onRepair = onRepair,
            onCancel = onCancel,
            onDelete = onDelete,
            onExtend = onExtend,
            onTrim = onTrim,
            onRefresh = onRefresh,
            modifier = modifier
        )
    } else {
        OfflineMapsEmptyStatusBody(uiState = uiState, onRefresh = onRefresh, modifier = modifier)
    }
}

@Composable
private fun OfflineCountriesLazyList(
    uiState: OfflineMapsUiState,
    onToggleGroup: (String) -> Unit,
    onSelectCountry: (String) -> Unit,
    onSetIncludesDetail: (Boolean) -> Unit,
    onSetIncludesElevation: (Boolean) -> Unit,
    onUseOpenHikesMap: () -> Unit,
    onDownload: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRepair: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (String) -> Unit,
    onExtend: (String) -> Unit,
    onTrim: (String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val actions = CountryRowCallbacks(
        onSelect = onSelectCountry,
        onDownload = onDownload,
        onRetry = onRetry,
        onRepair = onRepair,
        onCancel = onCancel,
        onDelete = onDelete,
        onExtend = onExtend,
        onTrim = onTrim
    )

    // The list restores its own position. Only a new sort or map selection may move it.
    var listedSort by rememberSaveable { mutableStateOf(uiState.sort) }
    var lastReveal by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(uiState.sort, uiState.scrollRevealTick) {
        val sortChanged = listedSort != uiState.sort
        val revealChanged = lastReveal != uiState.scrollRevealTick
        listedSort = uiState.sort
        lastReveal = uiState.scrollRevealTick
        val targetIndex = if (revealChanged) {
            uiState.scrollRevealCountryId?.let { findRevealIndex(uiState, it) }
        } else {
            null
        }
        if (targetIndex != null) {
            listState.animateScrollToItem(targetIndex)
        } else if (sortChanged) {
            listState.scrollToItem(0)
        }
    }

    // The failure notice stays above the list rather than inside it: a lazy item inserted above
    // rows already on screen keeps those rows anchored and would leave the notice, and its only
    // Retry, scrolled out of view.
    Column(modifier = modifier.fillMaxSize()) {
        if (uiState.showCatalogRefreshFailure) {
            OfflineMapsRefreshFailureBanner(
                isRetrying = uiState.isRetryingCatalogRefresh,
                onRetry = onRefresh,
                modifier = Modifier.padding(start = HorizontalPadding, end = HorizontalPadding, bottom = ItemSpacing)
            )
        }
        OfflineCountriesList(
            uiState = uiState,
            listState = listState,
            actions = actions,
            onToggleGroup = onToggleGroup,
            onSetIncludesDetail = onSetIncludesDetail,
            onSetIncludesElevation = onSetIncludesElevation,
            onUseOpenHikesMap = onUseOpenHikesMap,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun OfflineCountriesList(
    uiState: OfflineMapsUiState,
    listState: LazyListState,
    actions: CountryRowCallbacks,
    onToggleGroup: (String) -> Unit,
    onSetIncludesDetail: (Boolean) -> Unit,
    onSetIncludesElevation: (Boolean) -> Unit,
    onUseOpenHikesMap: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.OFFLINE_MAPS_SCREEN),
        contentPadding = PaddingValues(
            start = HorizontalPadding,
            end = HorizontalPadding,
            bottom = ListBottomPadding
        ),
        verticalArrangement = Arrangement.spacedBy(ItemSpacing)
    ) {
        if (uiState.isSearching) {
            addSearchItems(uiState = uiState, actions = actions)
        } else {
            addBrowseContent(
                uiState = uiState,
                onToggleGroup = onToggleGroup,
                onSetIncludesDetail = onSetIncludesDetail,
                onSetIncludesElevation = onSetIncludesElevation,
                onUseOpenHikesMap = onUseOpenHikesMap,
                actions = actions
            )
        }
    }
}

private fun LazyListScope.addBrowseContent(
    uiState: OfflineMapsUiState,
    onToggleGroup: (String) -> Unit,
    onSetIncludesDetail: (Boolean) -> Unit,
    onSetIncludesElevation: (Boolean) -> Unit,
    onUseOpenHikesMap: () -> Unit,
    actions: CountryRowCallbacks
) {
    item(key = "head") {
        OfflineMapsHeadCard(
            includesDetail = uiState.includesDetail,
            includesElevation = uiState.includesElevation,
            showUseOpenHikesBanner = uiState.showUseOpenHikesBanner,
            activeMapStyleId = uiState.activeMapStyleId,
            onSetIncludesDetail = onSetIncludesDetail,
            onSetIncludesElevation = onSetIncludesElevation,
            onUseOpenHikesMap = onUseOpenHikesMap
        )
    }
    addActionSections(uiState = uiState, actions = actions)
    uiState.sections.forEach { section ->
        addBrowseSection(
            section = section,
            uiState = uiState,
            onToggleGroup = onToggleGroup,
            actions = actions
        )
    }
    item(key = "footer") {
        Text(
            text = stringResource(R.string.offline_maps_footer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
        )
    }
}

private data class CountryRowCallbacks(
    val onSelect: (String) -> Unit,
    val onDownload: (String) -> Unit,
    val onRetry: (String) -> Unit,
    val onRepair: (String) -> Unit,
    val onCancel: (String) -> Unit,
    val onDelete: (String) -> Unit,
    val onExtend: (String) -> Unit,
    val onTrim: (String) -> Unit
)

private fun LazyListScope.addSearchItems(uiState: OfflineMapsUiState, actions: CountryRowCallbacks) {
    if (uiState.searchResults.isEmpty()) {
        item(key = "search-empty") {
            OfflineMapsStatusCard(
                iconRes = OpenHikesIcons.Search,
                title = stringResource(R.string.offline_maps_search_empty_title, uiState.searchQuery.trim()),
                body = stringResource(R.string.offline_maps_search_empty_body),
                testTag = OpenHikesTestTags.OFFLINE_MAPS_EMPTY_SEARCH
            )
        }
        return
    }
    items(items = uiState.searchResults, key = { "search-${it.country.id}" }) { entry ->
        BindCountryRow(entry = entry, namesCountry = true, uiState = uiState, actions = actions)
    }
}

private fun LazyListScope.addActionSections(uiState: OfflineMapsUiState, actions: CountryRowCallbacks) {
    if (uiState.unfinished.isNotEmpty()) {
        item(key = "header-unfinished") {
            SectionHeading(title = stringResource(R.string.offline_maps_section_unfinished))
        }
        items(items = uiState.unfinished, key = { "unfinished-${it.country.id}" }) { entry ->
            BindCountryRow(entry = entry, namesCountry = true, uiState = uiState, actions = actions)
        }
    }
    if (uiState.downloaded.isNotEmpty()) {
        item(key = "header-downloaded") {
            SectionHeading(title = stringResource(R.string.offline_maps_section_downloaded))
        }
        items(items = uiState.downloaded, key = { "downloaded-${it.country.id}" }) { entry ->
            BindCountryRow(entry = entry, namesCountry = true, uiState = uiState, actions = actions)
        }
    }
}

private fun LazyListScope.addBrowseSection(
    section: OfflineDirectorySection,
    uiState: OfflineMapsUiState,
    onToggleGroup: (String) -> Unit,
    actions: CountryRowCallbacks
) {
    item(key = "section-${section.id}") {
        val headerTitle = when (section.kind) {
            OfflineDirectorySectionKind.NEARBY -> stringResource(R.string.offline_maps_section_nearby)
            OfflineDirectorySectionKind.ALL_COUNTRIES -> stringResource(R.string.offline_maps_section_all)
            OfflineDirectorySectionKind.LETTER -> section.title
        }
        SectionHeading(title = headerTitle)
    }
    section.items.forEach { item ->
        when (item) {
            is OfflineDirectoryItem.CountryItem -> item(key = item.stableKey) {
                BindCountryRow(
                    entry = item.entry,
                    namesCountry = item.namesCountry,
                    uiState = uiState,
                    actions = actions
                )
            }

            is OfflineDirectoryItem.GroupItem -> {
                val isExpanded = item.groupId in uiState.expandedGroups
                item(key = item.stableKey) {
                    OfflineCountryGroupHeader(
                        group = item,
                        isExpanded = isExpanded,
                        onToggle = { onToggleGroup(item.groupId) }
                    )
                }
                if (isExpanded) {
                    items(items = item.regions, key = { "group-${item.groupId}-${it.country.id}" }) { region ->
                        BindCountryRow(
                            entry = region,
                            namesCountry = false,
                            uiState = uiState,
                            actions = actions,
                            modifier = Modifier.padding(start = 16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BindCountryRow(
    entry: OfflineCountryEntry,
    namesCountry: Boolean,
    uiState: OfflineMapsUiState,
    actions: CountryRowCallbacks,
    modifier: Modifier = Modifier
) {
    val id = entry.country.id
    val installedRecord = uiState.installed[id]
    val download = uiState.downloads[id]?.let { download ->
        val bytes = uiState.downloadWrittenBytes[id] ?: return@let download
        // A new flow starts with this snapshot's bytes even before its collector runs.
        val writtenBytes = key(bytes) { bytes.collectAsStateWithLifecycle().value }
        download.copy(writtenBytes = writtenBytes)
    }
    val needsRepair = installedRecord != null && uiState.unopenable[id].orEmpty().isNotEmpty()
    OfflineCountryRow(
        entry = entry,
        namesCountry = namesCountry,
        installedRecord = installedRecord,
        download = download,
        needsRepair = needsRepair,
        isSelected = uiState.selectedCountryId == id,
        onSelect = { actions.onSelect(id) },
        onDownload = { actions.onDownload(id) },
        onRetry = { actions.onRetry(id) },
        onRepair = { actions.onRepair(id) },
        onCancel = { actions.onCancel(id) },
        onDelete = { actions.onDelete(id) },
        additionOffer = uiState.additions[id],
        removalOffer = uiState.removals[id],
        onExtend = { actions.onExtend(id) },
        onTrim = { actions.onTrim(id) },
        modifier = modifier
    )
}

@Composable
private fun SectionHeading(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 4.dp, top = 6.dp)
            .semantics { heading() }
    )
}

private fun findRevealIndex(uiState: OfflineMapsUiState, targetId: String): Int? {
    val itemCountryIds = buildList {
        if (uiState.isSearching) {
            uiState.searchResults.forEach { add(it.country.id) }
        } else {
            appendBrowseCountryIds(uiState, this)
        }
    }
    return itemCountryIds.indexOf(targetId).takeIf { it >= 0 }
}

private fun appendBrowseCountryIds(uiState: OfflineMapsUiState, out: MutableList<String?>) {
    out.add(null) // head
    if (uiState.unfinished.isNotEmpty()) {
        out.add(null)
        uiState.unfinished.forEach { out.add(it.country.id) }
    }
    if (uiState.downloaded.isNotEmpty()) {
        out.add(null)
        uiState.downloaded.forEach { out.add(it.country.id) }
    }
    uiState.sections.forEach { section ->
        out.add(null)
        appendSectionCountryIds(section, uiState.expandedGroups, out)
    }
}

private fun appendSectionCountryIds(
    section: OfflineDirectorySection,
    expandedGroups: Set<String>,
    out: MutableList<String?>
) {
    section.items.forEach { item ->
        when (item) {
            is OfflineDirectoryItem.CountryItem -> out.add(item.entry.country.id)
            is OfflineDirectoryItem.GroupItem -> {
                out.add(null)
                if (item.groupId in expandedGroups) {
                    item.regions.forEach { out.add(it.country.id) }
                }
            }
        }
    }
}
