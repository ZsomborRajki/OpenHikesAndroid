package app.openhikes.feature.hikes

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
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
import app.openhikes.core.ui.components.announced
import app.openhikes.core.ui.components.rememberHikeLineLookup
import app.openhikes.core.ui.components.rememberReorderListState
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import app.openhikes.core.ui.navigation.RouteBackHandler
import app.openhikes.core.ui.picker.launchPicker
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.util.Locale

private val HorizontalPadding = 16.dp
private val InnerSpacing = 10.dp
private val ContentSpacing = 12.dp
private val CardCornerRadius = 24.dp
private val CardPadding = 20.dp
private val EmptyIconSize = 28.dp
private val TouchTargetMinSize = 48.dp
private val BannerCornerRadius = 16.dp
private val BannerPadding = 12.dp
private val ListBottomPadding = 20.dp

/**
 * Stateful hike library route inside the adaptive bottom sheet or side panel.
 */
@Composable
fun HikeLibraryRoute(
    onOpenHike: (HikeId) -> Unit,
    onHikeDeleted: (HikeId) -> Unit,
    modifier: Modifier = Modifier,
    onOpenTotals: () -> Unit = {},
    onOpenWalk: (HikeId, String) -> Unit = { _, _ -> },
    headerAction: @Composable () -> Unit = {},
    importRequested: Boolean = false,
    onImportRequestConsumed: () -> Unit = {},
    viewModel: HikeLibraryViewModel = hiltViewModel(),
    historyViewModel: LibraryHistoryViewModel = hiltViewModel()
) {
    NavigateAfterWork(viewModel.deletedHikes, onHikeDeleted)
    InteractionHapticsEffect(viewModel.moveHaptics)
    val locales = LocalConfiguration.current.locales
    LaunchedEffect(locales) { viewModel.onLocaleShown(Locale.getDefault()) }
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
        viewModel.onImportGpxUris(uris.map { it.toString() })
    }

    LaunchedEffect(importRequested) {
        if (importRequested) {
            onImportRequestConsumed()
            if (!viewModel.isImporting) {
                importLauncher.launchPicker(arrayOf("*/*"), viewModel::onImportPickerUnavailable)
            }
        }
    }

    HikeLibraryScreen(
        uiState = uiState,
        onOpenTotals = onOpenTotals,
        headerAction = headerAction,
        onOpenHike = onOpenHike,
        onRequestDelete = viewModel::onRequestDelete,
        onRetryLinkRemoval = viewModel::onRetryLinkRemoval,
        onConfirmDelete = viewModel::onConfirmDelete,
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
 * While [history] is shown, the list is the hiker's activities rather than the hikes
 * ([LibraryHistoryList]), under the hike under way.
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
fun HikeLibraryScreen(
    uiState: HikeLibraryUiState,
    onOpenHike: (HikeId) -> Unit,
    onRequestDelete: (HikeSummary) -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    modifier: Modifier = Modifier,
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
    onMoveHike: (HikeId, Int) -> Unit = { _, _ -> },
    history: LibraryHistoryUiState = LibraryHistoryUiState(),
    onToggleHistory: () -> Unit = {},
    onOpenWalk: (HikeId, String) -> Unit = { _, _ -> },
    onRetryHistory: () -> Unit = {},
    onRetryLinkRemoval: () -> Unit = {},
    lines: HikeLineLookup<HikeId> = HikeLineLookup.None
) {
    val canReorder = remember(uiState.hikes, uiState.activeHikeId) {
        val activePresent = uiState.activeHikeId != null && uiState.hikes.any { it.id == uiState.activeHikeId }
        val movable = if (activePresent) uiState.hikes.size - 1 else uiState.hikes.size
        movable > 1
    }

    RouteBackHandler(enabled = uiState.isReordering, onBack = onExitReorderMode)

    Column(
        modifier = modifier
            .fillMaxSize()
            // In a low side panel with large text what stands above the notice leaves it less than a
            // line, so the whole page scrolls while the notice is all that it has to show.
            .then(if (uiState.showsLibraryNotice) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = HorizontalPadding)
    ) {
        LibraryActionsHeader(
            totalCount = uiState.savedHikeCount,
            isImporting = uiState.isImporting,
            importProgress = uiState.importProgress,
            onStopImport = onStopImport,
            linkRemoval = uiState.linkRemoval,
            onRetryLinkRemoval = onRetryLinkRemoval,
            trailingAction = headerAction
        )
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
        if (uiState.linkRemoval != HikeLibraryUiState.LinkRemoval.NONE) {
            Spacer(modifier = Modifier.height(ContentSpacing))
            LibraryBanner(
                message = stringResource(R.string.hike_link_pending),
                onAction = onRetryLinkRemoval,
                actionLabel = stringResource(R.string.shared_hike_try_again),
                actionEnabled = uiState.linkRemoval == HikeLibraryUiState.LinkRemoval.PENDING,
                actionTag = OpenHikesTestTags.HIKE_LINK_RETRY_BUTTON,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                maxMessageHeight = 96.dp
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
        } else if (history.isShown && !uiState.isReordering) {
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
                canReorder = canReorder,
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
            hasLink = uiState.pendingDeleteHasLink,
            driveSyncEnabled = uiState.driveSyncEnabled,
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
    val importError = when {
        uiState.importPickerFailures > 0 -> stringResource(R.string.hikes_import_error_no_file_picker)
        else -> uiState.importError?.let { importErrorText(it) }
    }
    if (importError != null) {
        Spacer(modifier = Modifier.height(ContentSpacing))
        // Its own message, not new words in the last one, which TalkBack would read twice.
        key(uiState.importPickerFailures > 0) {
            LibraryErrorBanner(
                message = importError,
                onDismiss = onDismissImportError,
                tag = OpenHikesTestTags.HIKE_IMPORT_ERROR,
                occurrence = uiState.importPickerFailures
            )
        }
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
    canReorder: Boolean,
    onOpenHike: (HikeId) -> Unit,
    onRequestDelete: (HikeSummary) -> Unit,
    onEnterReorderMode: () -> Unit,
    onMoveHike: (HikeId, Int) -> Unit,
    lines: HikeLineLookup<HikeId>,
    modifier: Modifier = Modifier
) {
    when {
        !uiState.isLoaded -> Spacer(modifier = modifier)
        uiState.hikes.isEmpty() -> {
            Column(modifier = modifier.fillMaxWidth()) {
                EmptyLibraryCard(uiState.driveSyncEnabled)
            }
        }
        else -> {
            HikeLibraryRowsList(
                uiState = uiState,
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
    canReorder: Boolean,
    onOpenHike: (HikeId) -> Unit,
    onRequestDelete: (HikeSummary) -> Unit,
    onEnterReorderMode: () -> Unit,
    onMoveHike: (HikeId, Int) -> Unit,
    lines: HikeLineLookup<HikeId>,
    modifier: Modifier = Modifier
) {
    val hikes = uiState.hikes
    val firstHikeId = hikes.firstOrNull()?.id
    val listState = rememberLibraryListState(
        sort = uiState.sort,
        isReordering = uiState.isReordering,
        firstHikeId = firstHikeId,
        itemCount = hikes.size
    )
    val hikeIds = remember(hikes) { hikes.map { it.id.value } }
    val moveHike = remember(onMoveHike) { { id: String, offset: Int -> onMoveHike(HikeId(id), offset) } }
    val reorderList = rememberReorderListState(hikeIds, uiState.isReordering, moveHike, listState)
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
        itemsIndexed(
            items = hikes,
            key = { _, hike -> hike.id.value }
        ) { index, hike ->
            val isPinned = hike.id == uiState.activeHikeId
            val rowReorderTrigger = if (canReorder && !isPinned) onEnterReorderMode else null
            HikeRow(
                hike = hike,
                distanceUnit = uiState.distanceUnit,
                isSelected = hike.id == uiState.selectedHikeId,
                walkPhase = if (hike.id == uiState.walkedHikeId) uiState.walkedPhase else null,
                isRecording = hike.id == uiState.recordingHikeId,
                isReordering = uiState.isReordering,
                isPinned = isPinned,
                canMoveUp = uiState.isReordering && !isPinned && index > minMovableIndex,
                canMoveDown = uiState.isReordering && !isPinned && index < hikes.lastIndex,
                onClick = { onOpenHike(hike.id) },
                onDeleteClick = { onRequestDelete(hike) },
                // By id, never by the row's index, which would run every row a landing hike or a new sort
                // shifts, and means another hike once the list has changed.
                onMoveUp = { reorderList.onMoveRow(hike.id.value, -1) },
                onMoveDown = { reorderList.onMoveRow(hike.id.value, 1) },
                onRequestReorder = rowReorderTrigger,
                lines = lines
            )
        }
    }
}

@Composable
private fun rememberLibraryListState(
    sort: HikeListSort,
    isReordering: Boolean,
    firstHikeId: HikeId?,
    itemCount: Int
): LazyListState {
    val listState = rememberLazyListState()
    // Saved with the list, as all of what follows, so a hike that came to the top while the list was
    // away (a recording started from a screen opened over it) still brings the list to the top.
    var previousFirstId by rememberSaveable { mutableStateOf(firstHikeId?.value) }
    var previousCount by rememberSaveable { mutableIntStateOf(itemCount) }
    // Coming back from a hike opened from the list is no new order: the list stays where the hiker
    // left it rather than starting again at the top.
    var listedSort by rememberSaveable { mutableStateOf(sort.rawValue) }
    LaunchedEffect(sort) {
        if (sort.rawValue != listedSort) {
            listedSort = sort.rawValue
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
    linkRemoval: HikeLibraryUiState.LinkRemoval,
    onRetryLinkRemoval: () -> Unit,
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Large text can wrap it beside the weather. The lowered sheet has room for one line, which
                // then ends in an ellipsis instead of a second one cut through its letters.
                overflow = TextOverflow.Ellipsis
            )
        }
        if (linkRemoval != HikeLibraryUiState.LinkRemoval.NONE) {
            PendingLinkWarning(linkRemoval, onRetryLinkRemoval)
        }
        if (isImporting) {
            Spacer(modifier = Modifier.width(InnerSpacing))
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

/** Only the header fits at peek. Keep the warning and retry reachable without raising the sheet. */
@Composable
private fun PendingLinkWarning(removal: HikeLibraryUiState.LinkRemoval, onRetry: () -> Unit) {
    var showWarning by rememberSaveable { mutableStateOf(false) }
    val message = stringResource(R.string.hike_link_pending)
    IconButton(
        onClick = { showWarning = true },
        modifier = Modifier.size(TouchTargetMinSize).testTag(OpenHikesTestTags.HIKE_LINK_WARNING_BUTTON)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Warning),
            contentDescription = message,
            tint = MaterialTheme.colorScheme.error
        )
    }
    if (showWarning) {
        AlertDialog(
            onDismissRequest = { showWarning = false },
            text = { Text(text = message, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(
                    onClick = onRetry,
                    enabled = removal == HikeLibraryUiState.LinkRemoval.PENDING,
                    modifier = Modifier.testTag(OpenHikesTestTags.HIKE_LINK_DIALOG_RETRY_BUTTON)
                ) {
                    Text(text = stringResource(R.string.shared_hike_try_again))
                }
            },
            dismissButton = {
                TextButton(onClick = { showWarning = false }) {
                    Text(text = stringResource(R.string.hikes_error_dismiss))
                }
            }
        )
    }
}

@Composable
private fun EmptyLibraryCard(driveSyncEnabled: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.HIKE_EMPTY_STATE)
    ) {
        Column(
            modifier = Modifier.padding(CardPadding),
            verticalArrangement = Arrangement.spacedBy(InnerSpacing)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Landscape),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(EmptyIconSize)
            )
            Text(
                text = stringResource(
                    if (driveSyncEnabled) R.string.hikes_empty_drive_title else R.string.hikes_empty_title
                ),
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
private fun LibraryErrorBanner(message: String, onDismiss: () -> Unit, tag: String, occurrence: Int = 0) {
    LibraryBanner(
        message = message,
        onAction = onDismiss,
        tag = tag,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        occurrence = occurrence
    )
}

/** Says [message], which TalkBack reads out as it appears and again with each new [occurrence]. */
@Composable
internal fun LibraryBanner(
    message: String,
    onAction: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    tag: String? = null,
    actionTag: String? = null,
    actionLabel: String = stringResource(R.string.hikes_error_dismiss),
    actionEnabled: Boolean = true,
    maxMessageHeight: Dp = Dp.Unspecified,
    occurrence: Int = 0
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
            .then(if (tag == null) Modifier else Modifier.testTag(tag))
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
                    .announced(occurrence)
            )
            TextButton(
                onClick = onAction,
                enabled = actionEnabled,
                modifier = Modifier
                    .defaultMinSize(minHeight = TouchTargetMinSize)
                    .then(if (actionTag == null) Modifier else Modifier.testTag(actionTag))
            ) {
                Text(
                    text = actionLabel,
                    color = if (actionEnabled) contentColor else Color.Unspecified
                )
            }
        }
    }
}

@Composable
internal fun DeleteHikeConfirmationDialog(
    hikeTitle: String,
    hasLink: Boolean,
    driveSyncEnabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.HIKE_DELETE_DIALOG),
        title = { Text(text = stringResource(R.string.hikes_delete_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val message = if (driveSyncEnabled) {
                    R.string.hikes_delete_synced_dialog_body
                } else {
                    R.string.hikes_delete_dialog_body
                }
                Text(text = stringResource(message, hikeTitle))
                if (hasLink) Text(text = stringResource(R.string.hike_link_delete_note))
            }
        },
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
