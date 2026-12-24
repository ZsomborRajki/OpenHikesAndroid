package app.openhikes.feature.hikes

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.ui.components.HikeLineLookup
import app.openhikes.core.ui.components.HikeRow
import app.openhikes.core.ui.components.LibraryUnavailableNotice
import app.openhikes.core.ui.components.NeutralButton
import app.openhikes.core.ui.components.rememberHikeLineLookup
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val HorizontalPadding = 16.dp
private val SearchChromeGap = 10.dp
private val ContentSpacing = 12.dp
private val CardCornerRadius = 24.dp
private val CardPadding = 20.dp
private val EmptyIconSize = 28.dp
private val TouchTargetMinSize = 48.dp
private val BannerCornerRadius = 16.dp
private val BannerPadding = 12.dp
private val ListBottomPadding = 20.dp

/** What a row's moves do while the list is not being reordered, when the row offers none. */
private val NoMove: () -> Unit = {}

/**
 * Stateful hike library route inside the adaptive bottom sheet or side panel.
 */
@Composable
fun HikeLibraryRoute(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHike: (HikeId) -> Unit,
    onHikeDeleted: (HikeId) -> Unit,
    modifier: Modifier = Modifier,
    showSearchHeader: Boolean = true,
    onOpenTotals: () -> Unit = {},
    onOpenWalk: (HikeId, String) -> Unit = { _, _ -> },
    headerAction: @Composable () -> Unit = {},
    importRequested: Boolean = false,
    onImportRequestConsumed: () -> Unit = {},
    viewModel: HikeLibraryViewModel = hiltViewModel(),
    historyViewModel: LibraryHistoryViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val history by historyViewModel.uiState.collectAsStateWithLifecycle()
    if (history.isShown) {
        // A new month, or an outing ahead beginning, shows without leaving the list.
        TimeChangeEffect(onTimeChanged = historyViewModel::onTimeChanged)
    }
    val lines = rememberHikeLineLookup(viewModel.rowLines.collectAsStateWithLifecycle())
    // Several files in one trip, so a trek kept as one file per day is one pick rather than one per day.
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.onImportGpxUris(uris.map { it.toString() })
    }

    LaunchedEffect(importRequested) {
        if (importRequested) {
            onImportRequestConsumed()
            if (!viewModel.isImporting) importLauncher.launch(arrayOf("*/*"))
        }
    }

    HikeLibraryScreen(
        uiState = uiState,
        searchQuery = searchQuery,
        onSearchQueryChange = onSearchQueryChange,
        onClearSearch = onClearSearch,
        onSearchFocusChanged = onSearchFocusChanged,
        onOpenSettings = onOpenSettings,
        onOpenTotals = onOpenTotals,
        headerAction = headerAction,
        onOpenHike = onOpenHike,
        onRequestDelete = viewModel::onRequestDelete,
        onConfirmDelete = { viewModel.onConfirmDelete(onHikeDeleted) },
        onCancelDelete = viewModel::onCancelDelete,
        onDismissImportError = viewModel::onDismissImportError,
        onDismissImportReport = viewModel::onDismissImportReport,
        onDismissImportSummary = viewModel::onDismissImportSummary,
        onStopImport = viewModel::onStopImport,
        onToggleImportTrack = viewModel::onToggleImportTrack,
        onConfirmTrackChoice = viewModel::onConfirmTrackChoice,
        onCancelTrackChoice = viewModel::onCancelTrackChoice,
        onDismissActionError = viewModel::onDismissActionError,
        onSelectSort = viewModel::onSelectSort,
        onEnterReorderMode = viewModel::onEnterReorderMode,
        onExitReorderMode = viewModel::onExitReorderMode,
        onMoveHike = viewModel::onMoveHike,
        showSearchHeader = showSearchHeader,
        history = history,
        onToggleHistory = historyViewModel::onToggle,
        onOpenWalk = onOpenWalk,
        onRetryHistory = historyViewModel::onRetry,
        lines = lines,
        modifier = modifier
    )
}

/**
 * Stateless hike library screen shared across runtime, Compose tests, and screenshots.
 *
 * While [history] is shown, and no search is typed, the list is the hiker's activities rather than
 * the hikes ([LibraryHistoryList]), under the hike under way.
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
fun HikeLibraryScreen(
    uiState: HikeLibraryUiState,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHike: (HikeId) -> Unit,
    onRequestDelete: (HikeSummary) -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    modifier: Modifier = Modifier,
    showSearchHeader: Boolean = true,
    headerAction: @Composable () -> Unit = {},
    onOpenTotals: () -> Unit = {},
    onDismissImportError: () -> Unit = {},
    onDismissImportReport: () -> Unit = {},
    onDismissImportSummary: () -> Unit = {},
    onStopImport: () -> Unit = {},
    onToggleImportTrack: (Int) -> Unit = {},
    onConfirmTrackChoice: () -> Unit = {},
    onCancelTrackChoice: () -> Unit = {},
    onDismissActionError: () -> Unit = {},
    onSelectSort: (HikeListSort) -> Unit = {},
    onEnterReorderMode: () -> Unit = {},
    onExitReorderMode: () -> Unit = {},
    onMoveHike: (Int, Int) -> Unit = { _, _ -> },
    history: LibraryHistoryUiState = LibraryHistoryUiState(),
    onToggleHistory: () -> Unit = {},
    onOpenWalk: (HikeId, String) -> Unit = { _, _ -> },
    onRetryHistory: () -> Unit = {},
    lines: HikeLineLookup<HikeId> = HikeLineLookup.None
) {
    val filteredHikes = remember(uiState.hikes, searchQuery) {
        filterHikes(uiState.hikes, searchQuery)
    }
    val canReorder = remember(uiState.hikes, uiState.activeHikeId) {
        val activePresent = uiState.activeHikeId != null && uiState.hikes.any { it.id == uiState.activeHikeId }
        val movable = if (activePresent) uiState.hikes.size - 1 else uiState.hikes.size
        movable > 1
    }

    BackHandler(enabled = uiState.isReordering && searchQuery.isBlank(), onBack = onExitReorderMode)
    LaunchedEffect(searchQuery.isNotBlank()) {
        if (searchQuery.isNotBlank() && uiState.isReordering) {
            onExitReorderMode()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            // In a low side panel with large text what stands above the notice leaves it less than a
            // line, so the whole page scrolls while the notice is all that it has to show.
            .then(if (uiState.showsLibraryNotice) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = HorizontalPadding)
    ) {
        if (showSearchHeader) {
            SearchAndSettingsRow(
                searchQuery = searchQuery,
                onSearchQueryChange = onSearchQueryChange,
                onClearSearch = onClearSearch,
                onSearchFocusChanged = onSearchFocusChanged,
                onOpenSettings = onOpenSettings
            )
            Spacer(modifier = Modifier.height(ContentSpacing))
        }
        LibraryActionsHeader(
            totalCount = uiState.savedHikeCount,
            isImporting = uiState.isImporting,
            importProgress = uiState.importProgress,
            onStopImport = onStopImport,
            trailingAction = headerAction
        )
        if (searchQuery.isBlank()) {
            Spacer(modifier = Modifier.height(ContentSpacing))
            HikeLibrarySortBar(
                sort = uiState.sort,
                isCustomOrder = uiState.isCustomOrder,
                isReordering = uiState.isReordering,
                canReorder = canReorder,
                onSelectSort = onSelectSort,
                onEnterReorderMode = onEnterReorderMode,
                onExitReorderMode = onExitReorderMode,
                onOpenTotals = onOpenTotals,
                isHistoryShown = history.isShown,
                onToggleHistory = onToggleHistory
            )
        }
        LibraryErrorBanners(
            uiState = uiState,
            onDismissImportError = onDismissImportError,
            onDismissActionError = onDismissActionError
        )
        LibraryImportBanners(
            uiState = uiState,
            onDismissImportReport = onDismissImportReport,
            onDismissImportSummary = onDismissImportSummary
        )
        Spacer(modifier = Modifier.height(ContentSpacing))
        if (uiState.showsLibraryNotice) {
            LibraryUnavailableNotice(modifier = Modifier.padding(bottom = ListBottomPadding))
        } else if (history.isShown && searchQuery.isBlank() && !uiState.isReordering) {
            val pinned = remember(uiState) { LibraryHistoryPinnedHike.of(uiState) }
            LibraryHistoryList(
                content = history.content,
                distanceUnit = uiState.distanceUnit,
                pinned = pinned,
                onOpenHike = onOpenHike,
                onOpenWalk = onOpenWalk,
                onRetry = onRetryHistory,
                lines = lines,
                modifier = Modifier.weight(1f)
            )
        } else {
            HikeLibraryBody(
                uiState = uiState,
                searchQuery = searchQuery,
                filteredHikes = filteredHikes,
                canReorder = canReorder,
                onClearSearch = onClearSearch,
                onOpenHike = onOpenHike,
                onRequestDelete = onRequestDelete,
                onEnterReorderMode = onEnterReorderMode,
                onMoveHike = onMoveHike,
                lines = lines,
                modifier = Modifier.weight(1f)
            )
        }
    }

    uiState.pendingDeleteHike?.let { hike ->
        DeleteHikeConfirmationDialog(
            hikeTitle = hike.displayTitle,
            onConfirm = onConfirmDelete,
            onDismiss = onCancelDelete
        )
    }
    uiState.trackChoice?.let { choice ->
        GpxTrackChoiceSheet(
            state = choice,
            distanceUnit = uiState.distanceUnit,
            onToggleTrack = onToggleImportTrack,
            onConfirm = onConfirmTrackChoice,
            onCancel = onCancelTrackChoice
        )
    }
}

@Composable
private fun LibraryErrorBanners(
    uiState: HikeLibraryUiState,
    onDismissImportError: () -> Unit,
    onDismissActionError: () -> Unit
) {
    uiState.importError?.let { error ->
        Spacer(modifier = Modifier.height(ContentSpacing))
        LibraryErrorBanner(
            message = importErrorText(error),
            onDismiss = onDismissImportError,
            tag = OpenHikesTestTags.HIKE_IMPORT_ERROR
        )
    }
    if (uiState.actionError != null) {
        Spacer(modifier = Modifier.height(ContentSpacing))
        val actionMessageRes = if (uiState.actionError == HikeLibraryViewModel.SORT_ERROR_KEY) {
            R.string.hikes_save_failed_error
        } else {
            R.string.hikes_delete_failed_error
        }
        LibraryErrorBanner(
            message = stringResource(actionMessageRes),
            onDismiss = onDismissActionError,
            tag = OpenHikesTestTags.HIKE_ACTION_ERROR
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun HikeLibraryBody(
    uiState: HikeLibraryUiState,
    searchQuery: String,
    filteredHikes: List<HikeSummary>,
    canReorder: Boolean,
    onClearSearch: () -> Unit,
    onOpenHike: (HikeId) -> Unit,
    onRequestDelete: (HikeSummary) -> Unit,
    onEnterReorderMode: () -> Unit,
    onMoveHike: (Int, Int) -> Unit,
    lines: HikeLineLookup<HikeId>,
    modifier: Modifier = Modifier
) {
    when {
        !uiState.isLoaded -> Spacer(modifier = modifier)
        searchQuery.isNotBlank() && filteredHikes.isEmpty() -> {
            Column(modifier = modifier.fillMaxWidth()) {
                SearchEmptyResultsCard(query = searchQuery, onClearSearch = onClearSearch)
            }
        }
        filteredHikes.isEmpty() -> {
            Column(modifier = modifier.fillMaxWidth()) {
                EmptyLibraryCard()
            }
        }
        else -> {
            HikeLibraryRowsList(
                uiState = uiState,
                isSearching = searchQuery.isNotBlank(),
                filteredHikes = filteredHikes,
                canReorder = canReorder,
                onOpenHike = onOpenHike,
                onRequestDelete = onRequestDelete,
                onEnterReorderMode = onEnterReorderMode,
                onMoveHike = onMoveHike,
                lines = lines,
                modifier = modifier
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun HikeLibraryRowsList(
    uiState: HikeLibraryUiState,
    isSearching: Boolean,
    filteredHikes: List<HikeSummary>,
    canReorder: Boolean,
    onOpenHike: (HikeId) -> Unit,
    onRequestDelete: (HikeSummary) -> Unit,
    onEnterReorderMode: () -> Unit,
    onMoveHike: (Int, Int) -> Unit,
    lines: HikeLineLookup<HikeId>,
    modifier: Modifier = Modifier
) {
    val firstHikeId = filteredHikes.firstOrNull()?.id
    val listState = rememberLibraryListState(
        sort = uiState.sort,
        isSearching = isSearching,
        isReordering = uiState.isReordering,
        firstHikeId = firstHikeId,
        itemCount = filteredHikes.size
    )
    val isReorderingRows = !isSearching && uiState.isReordering
    val hasActiveAtTop = uiState.activeHikeId != null && firstHikeId == uiState.activeHikeId
    val minMovableIndex = if (hasActiveAtTop) 1 else 0
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.HIKE_LIST),
        contentPadding = PaddingValues(bottom = ListBottomPadding),
        verticalArrangement = Arrangement.spacedBy(ContentSpacing)
    ) {
        if (isSearching) {
            item(key = "your_hikes_header") {
                Text(
                    text = stringResource(R.string.hikes_your_hikes_header),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .semantics { heading() }
                        .testTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER)
                )
            }
        }
        itemsIndexed(
            items = filteredHikes,
            key = { _, hike -> hike.id.value }
        ) { index, hike ->
            val isPinned = hike.id == uiState.activeHikeId
            val rowReorderTrigger = if (!isSearching && canReorder && !isPinned) onEnterReorderMode else null
            HikeRow(
                hike = hike,
                distanceUnit = uiState.distanceUnit,
                isSelected = hike.id == uiState.selectedHikeId,
                walkPhase = if (hike.id == uiState.walkedHikeId) uiState.walkedPhase else null,
                isRecording = hike.id == uiState.recordingHikeId,
                isReordering = isReorderingRows,
                isPinned = isPinned,
                canMoveUp = isReorderingRows && !isPinned && index > minMovableIndex,
                canMoveDown = isReorderingRows && !isPinned && index < filteredHikes.lastIndex,
                onClick = { onOpenHike(hike.id) },
                onDeleteClick = { onRequestDelete(hike) },
                // Only while reordering: they hold the row's index, and would run every row a landing
                // hike or a new sort shifts, though the row shows the same.
                onMoveUp = if (isReorderingRows) ({ onMoveHike(index, index - 1) }) else NoMove,
                onMoveDown = if (isReorderingRows) ({ onMoveHike(index, index + 1) }) else NoMove,
                onRequestReorder = rowReorderTrigger,
                lines = lines
            )
        }
    }
}

@Composable
private fun rememberLibraryListState(
    sort: HikeListSort,
    isSearching: Boolean,
    isReordering: Boolean,
    firstHikeId: HikeId?,
    itemCount: Int
): LazyListState {
    val listState = rememberLazyListState()
    // Saved with the list, as all of what follows, so a hike that came to the top while the list was
    // away (a recording started from a screen opened over it) still brings the list to the top.
    var previousFirstId by rememberSaveable { mutableStateOf(firstHikeId?.value) }
    var previousCount by rememberSaveable { mutableIntStateOf(itemCount) }
    // Coming back from a hike opened from the list is no new order and no new search: the list
    // stays where the hiker left it rather than starting again at the top.
    var listedSort by rememberSaveable { mutableStateOf(sort.rawValue) }
    var listedWhileSearching by rememberSaveable { mutableStateOf(isSearching) }
    LaunchedEffect(sort, isSearching) {
        if (sort.rawValue != listedSort || isSearching != listedWhileSearching) {
            listedSort = sort.rawValue
            listedWhileSearching = isSearching
            listState.scrollToItem(0)
        }
    }
    LaunchedEffect(firstHikeId, itemCount, isReordering) {
        val newTopItem = firstHikeId != null && firstHikeId.value != previousFirstId
        val prependedAtTop = !isReordering && newTopItem && itemCount > previousCount
        previousFirstId = firstHikeId?.value
        previousCount = itemCount
        if (prependedAtTop) {
            listState.scrollToItem(0)
        }
    }
    return listState
}

/**
 * Title of the home sheet: what the sheet holds and how much of it, so the peeking sheet reads as
 * *My Hikes* the way a Google Maps sheet names what it lists. [totalCount] is null while how many
 * there are is not known, which keeps the line empty.
 */
@Composable
private fun LibraryActionsHeader(
    totalCount: Int?,
    isImporting: Boolean,
    importProgress: GpxImportProgress?,
    onStopImport: () -> Unit,
    trailingAction: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.hikes_library_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE)
            )
            Text(
                text = if (importProgress != null) {
                    stringResource(R.string.hikes_importing_file_of, importProgress.position, importProgress.total)
                } else if (isImporting) {
                    stringResource(R.string.hikes_importing)
                } else {
                    totalCount?.let { pluralStringResource(R.plurals.hikes_library_count, it, it) }.orEmpty()
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (isImporting) {
            Spacer(modifier = Modifier.width(SearchChromeGap))
            // A slow cloud file, or a long batch, can be stopped; what is already imported stays.
            NeutralButton(
                onClick = onStopImport,
                modifier = Modifier.testTag(OpenHikesTestTags.IMPORT_GPX_STOP_BUTTON)
            ) {
                Text(text = stringResource(R.string.hikes_import_stop))
            }
        } else {
            trailingAction()
        }
    }
}

@Composable
private fun SearchAndSettingsRow(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SearchChromeGap)
    ) {
        SearchPillField(
            searchQuery = searchQuery,
            onSearchQueryChange = onSearchQueryChange,
            onClearSearch = onClearSearch,
            onSearchFocusChanged = onSearchFocusChanged,
            modifier = Modifier.weight(1f)
        )
        FilledTonalIconButton(
            onClick = onOpenSettings,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            modifier = Modifier.testTag(OpenHikesTestTags.SETTINGS_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Settings),
                contentDescription = stringResource(R.string.hikes_settings_description)
            )
        }
    }
}

@Composable
private fun SearchPillField(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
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
            placeholder = {
                Text(
                    text = stringResource(R.string.hikes_search_placeholder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Icon(
                    painter = painterResource(OpenHikesIcons.Search),
                    contentDescription = null
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = onClearSearch,
                        modifier = Modifier
                            .defaultMinSize(minWidth = TouchTargetMinSize, minHeight = TouchTargetMinSize)
                            .testTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON)
                    ) {
                        Icon(
                            painter = painterResource(OpenHikesIcons.Close),
                            contentDescription = stringResource(R.string.hikes_search_clear_description)
                        )
                    }
                }
            },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    onSearchFocusChanged(focusState.isFocused)
                }
                .testTag(OpenHikesTestTags.MAP_SEARCH)
        )
    }
}

@Composable
private fun EmptyLibraryCard() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.HIKE_EMPTY_STATE)
    ) {
        Column(
            modifier = Modifier.padding(CardPadding),
            verticalArrangement = Arrangement.spacedBy(SearchChromeGap)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Landscape),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(EmptyIconSize)
            )
            Text(
                text = stringResource(R.string.hikes_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.hikes_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SearchEmptyResultsCard(query: String, onClearSearch: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.HIKE_SEARCH_EMPTY_STATE)
    ) {
        Column(
            modifier = Modifier.padding(CardPadding),
            verticalArrangement = Arrangement.spacedBy(SearchChromeGap)
        ) {
            Text(
                text = stringResource(R.string.hikes_search_no_results_title, query.trim()),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.hikes_search_no_results_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilledTonalButton(onClick = onClearSearch) {
                Text(text = stringResource(R.string.hikes_search_clear_button))
            }
        }
    }
}

@Composable
private fun LibraryErrorBanner(message: String, onDismiss: () -> Unit, tag: String) {
    LibraryBanner(
        message = message,
        onDismiss = onDismiss,
        tag = tag,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer
    )
}

@Composable
internal fun LibraryBanner(
    message: String,
    onDismiss: () -> Unit,
    tag: String,
    containerColor: Color,
    contentColor: Color,
    maxMessageHeight: Dp = Dp.Unspecified
) {
    // A long message scrolls inside the banner, so it never pushes the list, or Dismiss, away.
    val messageBound = if (maxMessageHeight == Dp.Unspecified) {
        Modifier
    } else {
        Modifier
            .heightIn(max = maxMessageHeight)
            .verticalScroll(rememberScrollState())
    }
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(BannerCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = BannerPadding, vertical = 8.dp),
            verticalAlignment = if (maxMessageHeight == Dp.Unspecified) Alignment.CenterVertically else Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                // Arrives after an import or a failed action, wherever focus is: TalkBack reads it out.
                modifier = Modifier
                    .weight(1f)
                    .then(messageBound)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = TouchTargetMinSize)
            ) {
                Text(
                    text = stringResource(R.string.hikes_error_dismiss),
                    color = contentColor
                )
            }
        }
    }
}

@Composable
internal fun DeleteHikeConfirmationDialog(hikeTitle: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.HIKE_DELETE_DIALOG),
        title = { Text(text = stringResource(R.string.hikes_delete_dialog_title)) },
        text = { Text(text = stringResource(R.string.hikes_delete_dialog_body, hikeTitle)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMinSize)
                    .testTag(OpenHikesTestTags.HIKE_DELETE_CONFIRM_BUTTON)
            ) {
                Text(
                    text = stringResource(R.string.hikes_delete_confirm),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMinSize)
                    .testTag(OpenHikesTestTags.HIKE_DELETE_CANCEL_BUTTON)
            ) {
                Text(text = stringResource(R.string.hikes_delete_cancel))
            }
        }
    )
}

@Composable
internal fun importErrorText(failure: GpxImportFailure): String = when (failure) {
    GpxImportFailure.MULTIPLE_TRACKS -> stringResource(R.string.hikes_import_error_multiple_tracks)
    GpxImportFailure.NO_USABLE_POINTS -> stringResource(R.string.hikes_import_error_no_usable_points)
    GpxImportFailure.TOO_LARGE -> stringResource(R.string.hikes_import_error_too_large)
    GpxImportFailure.TOO_SHORT -> stringResource(R.string.hikes_import_error_too_short)
    GpxImportFailure.UNREADABLE -> stringResource(R.string.hikes_import_error_unreadable)
    GpxImportFailure.NOT_SAVED -> stringResource(R.string.shared_hike_add_failed)
    GpxImportFailure.LIBRARY_UNAVAILABLE -> stringResource(R.string.hikes_import_error_library_unavailable)
}
