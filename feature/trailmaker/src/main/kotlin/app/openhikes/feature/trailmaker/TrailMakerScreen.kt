package app.openhikes.feature.trailmaker

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.withStateAtLeast
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.FirstRunTipCard
import app.openhikes.core.ui.components.RouteColoringPicker
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.collectAsCurrentValue
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import app.openhikes.core.ui.navigation.HoldBackWhileBusy
import app.openhikes.core.ui.navigation.RouteBackCommitEffect
import app.openhikes.core.ui.navigation.RouteBackHandler
import app.openhikes.core.ui.share.PhotoShareSheet
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ScreenHorizontalPadding = 16.dp
private val SectionSpacing = 12.dp
private val TopBarPaddingVertical = 6.dp
private val BottomContentPadding = 24.dp
private val MinTouchTarget = 48.dp
private val ColoringCardCornerRadius = 20.dp
private val ColoringCardPadding = 16.dp
private val ColoringCardSpacing = 8.dp

/**
 * Stateful Navigation 3 entry composable for Trail Maker. [isBackRequested] is a request from
 * outside the app to go back past it, answered as the hiker's own Back is once nothing is being
 * saved or closed. [isReturnedTo] is a request for Trail Maker itself that found it under other
 * screens: it is there to draw in then, not to open the trail it finished meanwhile.
 * [onBackRequestTaken] ends either request. [onCollapseSheet] uncovers the map for *Show on Map*.
 */
@Composable
fun TrailMakerRoute(
    onBack: () -> Unit,
    onSaved: (HikeId) -> Unit,
    modifier: Modifier = Modifier,
    isBackRequested: Boolean = false,
    isReturnedTo: Boolean = false,
    onBackRequestTaken: () -> Unit = {},
    onCollapseSheet: () -> Unit = {},
    viewModel: TrailMakerViewModel = hiltViewModel(),
    openPlaceShareSheet: (Context, String, String, String) -> Boolean = { context, title, body, chooserTitle ->
        PhotoShareSheet.openText(
            context = context,
            text = body,
            chooserTitle = chooserTitle,
            subject = title
        )
    }
) {
    InteractionHapticsEffect(viewModel.haptics)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Read only by the windows they are typed in, so a letter leaves the screen behind them alone.
    val nameDraft = viewModel.nameDraft.collectAsCurrentValue()
    val stopSearch = viewModel.stopSearch.collectAsCurrentValue()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val chooserTitle = stringResource(R.string.trail_place_share_chooser)
    // The view model words the map pins TalkBack reads, so a change of the app's language, which
    // recreates this screen around the same view model, has them worded again with the rows.
    val languageTags = LocalConfiguration.current.locales.toLanguageTags()
    LaunchedEffect(viewModel, languageTags) { viewModel.onLanguageShown(languageTags) }

    RouteBackCommitEffect { viewModel.onBackRequested(onBack) }

    // A save still waiting for paths ends with the screen, and one that is refused is explained here.
    HoldBackWhileBusy(
        isBusy = uiState.holdsBack,
        hasQuestion = uiState.hasUnseenStop,
        isBackRequested = isBackRequested,
        // A save can start before this screen is drawn with it, and the request waits for that too.
        onBack = { if (viewModel.onBackRequested(onBack)) onBackRequestTaken() },
        onBackRequestTaken = onBackRequestTaken
    )
    LaunchedEffect(uiState.hasUnseenStop) {
        // In front, that is: a Back still held may leave this screen covered.
        if (uiState.hasUnseenStop) lifecycleOwner.withStateAtLeast(Lifecycle.State.RESUMED) { viewModel.onStopSeen() }
    }
    LaunchedEffect(uiState.savedHikeId, uiState.closeCompleted, isReturnedTo) {
        if (isReturnedTo) {
            viewModel.onReturnedTo()
            onBackRequestTaken()
            return@LaunchedEffect
        }
        // Read anew: what this was drawn with may be the end onReturnedTo has just taken back.
        val finished = viewModel.uiState.value
        val hikeId = finished.savedHikeId
        if (hikeId == null && !finished.closeCompleted) return@LaunchedEffect
        if (hikeId != null) onSaved(hikeId) else onBack()
        viewModel.consumeNavigation()
    }

    LaunchedEffect(uiState.pendingPlaceShare) {
        val pending = uiState.pendingPlaceShare ?: return@LaunchedEffect
        val opened = lifecycleOwner.withStateAtLeast(Lifecycle.State.RESUMED) {
            openPlaceShareSheet(context, pending.title, pending.body, chooserTitle)
        }
        viewModel.onAction(TrailMakerAction.PlaceShareSheetResult(opened))
    }

    TrailMakerScreen(
        uiState = uiState,
        onBack = { viewModel.onBackRequested(onBack) },
        onCloseRequested = viewModel::onCloseRequested,
        onDiscardTrail = viewModel::onDiscardTrail,
        onKeepForLater = viewModel::onKeepForLater,
        onConfirmSave = viewModel::onConfirmSave,
        onRetryClose = viewModel::onRetryClose,
        onSharePlace = { title, body ->
            viewModel.onAction(TrailMakerAction.SharePlace(title = title, body = body))
        },
        onAction = { action ->
            viewModel.onAction(action)
            if (action == TrailMakerAction.ShowLegsWithoutPath) onCollapseSheet()
        },
        modifier = modifier,
        nameDraft = nameDraft,
        stopSearch = stopSearch
    )
}

/**
 * Stateless Material 3 Expressive Trail Maker screen hosted inside the adaptive sheet/side panel.
 * [nameDraft] and [stopSearch] change with every letter typed, so only their own windows read them.
 */
@Composable
fun TrailMakerScreen(
    uiState: TrailMakerUiState,
    onBack: () -> Unit,
    onCloseRequested: () -> Unit,
    onDiscardTrail: () -> Unit,
    onKeepForLater: () -> Unit,
    onConfirmSave: () -> Unit,
    onRetryClose: () -> Unit,
    onSharePlace: (String, String) -> Unit,
    onAction: (TrailMakerAction) -> Unit,
    modifier: Modifier = Modifier,
    nameDraft: () -> String = { "" },
    stopSearch: () -> TrailStopSearchUiState? = { null }
) {
    Box(modifier = modifier.fillMaxSize()) {
        // A pending change or a temporary drawing may have to stay here. Stored drawings
        // preview the previous entry through NavDisplay and check again at commit.
        val needsStorage = uiState.isDrawingUnstored || (uiState.isTemporaryStorage && !uiState.isEmpty)
        RouteBackHandler(enabled = needsStorage && !uiState.holdsBack, onBack = onBack)
        Column(modifier = Modifier.fillMaxSize()) {
            TrailMakerTopBar(
                drawing = uiState.drawing,
                onToggleDrawing = { onAction(TrailMakerAction.ToggleDrawing) },
                canBeSaved = uiState.canBeSaved && uiState.isEditingEnabled,
                canClose = uiState.isEditingEnabled,
                canLeave = !uiState.holdsBack,
                onBack = onBack,
                onSaveClick = { onAction(TrailMakerAction.OpenSaveDialog) },
                onCloseClick = onCloseRequested
            )

            TrailMakerContentList(
                uiState = uiState,
                onAction = onAction
            )
        }

        TrailMakerOverlays(
            uiState = uiState,
            nameDraft = nameDraft,
            stopSearch = stopSearch,
            onBack = onBack,
            onDiscardTrail = onDiscardTrail,
            onKeepForLater = onKeepForLater,
            onConfirmSave = onConfirmSave,
            onRetryClose = onRetryClose,
            onSharePlace = onSharePlace,
            onAction = onAction
        )
    }
}

@Composable
private fun TrailMakerContentList(uiState: TrailMakerUiState, onAction: (TrailMakerAction) -> Unit) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN),
        contentPadding = PaddingValues(
            start = ScreenHorizontalPadding,
            end = ScreenHorizontalPadding,
            top = TopBarPaddingVertical,
            // The last section brings the rest; see [section].
            bottom = BottomContentPadding - SectionSpacing
        )
    ) {
        temporaryStorageNoticeItem(uiState.isTemporaryStorage)

        drawingHintItem(uiState.drawing)
        section(key = "travel_mode") {
            TrailTravelModeBar(
                // Until the kept drawing is read, no mode is known to be its own.
                selectedMode = uiState.travelMode.takeUnless { uiState.isRestoring },
                enabled = uiState.isEditingEnabled,
                onSelectMode = { onAction(TrailMakerAction.SelectTravelMode(it)) }
            )
        }

        section(key = "route_card") {
            TrailRouteCard(
                uiState = uiState,
                onAction = onAction
            )
        }

        uiState.activeTip?.let { tip ->
            section(key = "maker_tip") {
                FirstRunTipCard(
                    tip = tip,
                    onDismiss = { onAction(TrailMakerAction.DismissTip(tip)) }
                )
            }
        }

        if (uiState.canSnapToPaths) {
            section(key = "follow_paths") {
                FollowPathsCard(
                    snapsToPaths = uiState.snapsToPaths,
                    enabled = uiState.isEditingEnabled,
                    onToggle = { onAction(TrailMakerAction.ToggleSnapToPaths(it)) }
                )
            }
        }

        trailMakerPlacesItems(uiState, endSpacing = SectionSpacing, onAction = onAction)

        if (uiState.showsColoringSection) {
            section(key = "on_map") {
                TrailMapColoringCard(
                    routeColoring = uiState.routeColoring,
                    isElevationAvailable = uiState.isElevationColoringAvailable,
                    hasSaveError = uiState.hasColoringSaveError,
                    onSelectColoring = { onAction(TrailMakerAction.SelectRouteColoring(it)) }
                )
            }
        }
    }
}

/**
 * One section of the list with the gap under it. The list spaces nothing itself, because the found
 * places are one card made of many items ([trailMakerPlacesItems]).
 */
private fun LazyListScope.section(key: String, content: @Composable () -> Unit) {
    item(key = key) {
        Box(modifier = Modifier.padding(bottom = SectionSpacing)) {
            content()
        }
    }
}

private fun LazyListScope.drawingHintItem(drawing: Boolean) {
    if (drawing) {
        section(key = "drawing_hint") {
            Text(
                text = stringResource(R.string.trail_draw_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

private fun LazyListScope.temporaryStorageNoticeItem(isTemporaryStorage: Boolean) {
    if (!isTemporaryStorage) return
    section(key = "temporary_storage_notice") {
        TrailMakerTemporaryStorageNotice()
    }
}

@Composable
private fun TrailMakerTemporaryStorageNotice(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(ColoringCardCornerRadius),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.trail_temporary_storage_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .padding(ColoringCardPadding)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_TEMPORARY_STORAGE_NOTICE)
        )
    }
}

@Composable
private fun TrailMapColoringCard(
    routeColoring: RouteColoring,
    isElevationAvailable: Boolean,
    hasSaveError: Boolean,
    onSelectColoring: (RouteColoring) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(ColoringCardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(ColoringCardPadding),
            verticalArrangement = Arrangement.spacedBy(ColoringCardSpacing)
        ) {
            Text(
                text = stringResource(R.string.trail_maker_on_map_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag(OpenHikesTestTags.TRAIL_DRAFT_COLORING)
            )
            RouteColoringPicker(
                selectedColoring = routeColoring,
                onSelectColoring = onSelectColoring,
                elevationUnavailableNote = if (isElevationAvailable) {
                    null
                } else {
                    stringResource(CoreUiR.string.route_coloring_trail_maker_elevation_note)
                }
            )
            if (hasSaveError) {
                Text(
                    text = stringResource(R.string.trail_maker_coloring_save_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(OpenHikesTestTags.TRAIL_DRAFT_COLORING_SAVE_ERROR)
                )
            }
        }
    }
}

@Composable
private fun TrailMakerOverlays(
    uiState: TrailMakerUiState,
    nameDraft: () -> String,
    stopSearch: () -> TrailStopSearchUiState?,
    onBack: () -> Unit,
    onDiscardTrail: () -> Unit,
    onKeepForLater: () -> Unit,
    onConfirmSave: () -> Unit,
    onRetryClose: () -> Unit,
    onSharePlace: (String, String) -> Unit,
    onAction: (TrailMakerAction) -> Unit
) {
    // A predictive Back preview draws this screen while the one above it still owns the window.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return
    TrailMakerDialogs(
        uiState = uiState,
        nameDraft = nameDraft,
        onBack = onBack,
        onDiscardTrail = onDiscardTrail,
        onKeepForLater = onKeepForLater,
        onConfirmSave = onConfirmSave,
        onRetryClose = onRetryClose,
        onAction = onAction
    )

    TrailStopSearchOverlay(stopSearch = stopSearch, onAction = onAction)

    uiState.placeCard?.let { card ->
        TrailPlaceCardDialog(
            card = card,
            distanceUnit = uiState.distanceUnit,
            onShare = onSharePlace,
            onAction = onAction
        )
    }

    if (uiState.showPlaceShareFailure) {
        AlertDialog(
            onDismissRequest = { onAction(TrailMakerAction.DismissPlaceShareFailure) },
            text = { Text(text = stringResource(CoreUiR.string.place_share_failed)) },
            confirmButton = {
                TextButton(onClick = { onAction(TrailMakerAction.DismissPlaceShareFailure) }) {
                    Text(text = stringResource(R.string.trail_refusal_ok))
                }
            },
            modifier = Modifier.testTag(OpenHikesTestTags.PLACE_SHARE_ERROR_DIALOG)
        )
    }
}

/**
 * Leaves with a Back arrow, not Close: this screen's own Close button discards the draft, and
 * the two must not be mistaken for each other.
 */
@Composable
private fun TrailMakerTopBar(
    drawing: Boolean,
    onToggleDrawing: () -> Unit,
    canBeSaved: Boolean,
    canClose: Boolean,
    canLeave: Boolean,
    onBack: () -> Unit,
    onSaveClick: () -> Unit,
    onCloseClick: () -> Unit
) {
    SheetHeader(
        title = stringResource(R.string.trail_maker_title),
        navigation = SheetHeaderNavigation.BACK,
        onNavigate = onBack,
        navigationTestTag = OpenHikesTestTags.TRAIL_MAKER_BACK,
        navigationEnabled = canLeave
    ) {
        FilledTonalIconToggleButton(
            checked = drawing,
            colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurface,
                checkedContainerColor = MaterialTheme.colorScheme.primary,
                checkedContentColor = MaterialTheme.colorScheme.onPrimary
            ),
            onCheckedChange = { onToggleDrawing() },
            enabled = canClose,
            modifier = Modifier.testTag(OpenHikesTestTags.TRAIL_DRAFT_DRAW)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Edit),
                contentDescription = stringResource(R.string.trail_draw_route)
            )
        }
        IconButton(
            onClick = onSaveClick,
            enabled = canBeSaved,
            modifier = Modifier
                .defaultMinSize(minWidth = MinTouchTarget, minHeight = MinTouchTarget)
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_SAVE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Check),
                contentDescription = stringResource(R.string.trail_maker_save_description)
            )
        }
        IconButton(
            onClick = onCloseClick,
            enabled = canClose,
            modifier = Modifier
                .defaultMinSize(minWidth = MinTouchTarget, minHeight = MinTouchTarget)
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_CLOSE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = stringResource(R.string.trail_maker_close_description)
            )
        }
    }
}
