package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.location.TrailWalkPermissionIssue
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.ElevationPlaceholderCard
import app.openhikes.core.ui.components.ElevationProfileChart
import app.openhikes.core.ui.components.HikeSegmentList
import app.openhikes.core.ui.components.JunctionWarningsNotice
import app.openhikes.core.ui.components.LibraryUnavailableBody
import app.openhikes.core.ui.components.TrailDifficultySection
import app.openhikes.core.ui.components.TrailSurfaceSection
import app.openhikes.core.ui.components.announced
import app.openhikes.core.ui.components.collectAsCurrentValue
import app.openhikes.core.ui.format.ClockPreferenceEffect
import app.openhikes.core.ui.format.rememberIs24HourClock
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import app.openhikes.core.ui.navigation.HikeDetailMapActions
import app.openhikes.core.ui.permission.PreciseLocationRequestEffect
import app.openhikes.core.ui.permission.PreciseLocationRequests
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private val DetailHorizontalPadding = 16.dp
private val DetailSectionSpacing = 16.dp
private val BannerCornerRadius = 16.dp
private val TouchTargetMinSize = 48.dp
private val EmptyWalkProgressFlow: StateFlow<TrailWalkProgressState> = MutableStateFlow(TrailWalkProgressState())

/**
 * Stateful hike detail destination scoping [HikeDetailViewModel] to [hikeId].
 */
@Composable
@Suppress("LongMethod") // One argument per screen callback; splitting would only scatter the wiring.
fun HikeDetailRoute(
    hikeId: HikeId,
    onBack: () -> Unit,
    onOpenRouteStyle: (HikeId) -> Unit,
    onOpenWalkSummary: (HikeId, String) -> Unit,
    onHikeDeleted: (HikeId) -> Unit,
    onCollapseSheet: () -> Unit,
    modifier: Modifier = Modifier,
    mapActions: HikeDetailMapActions? = null,
    onOpenRouteEdit: (HikeId) -> Unit = {},
    onOpenPlace: (HikeId, String) -> Unit = { _, _ -> },
    onOpenPlacesAround: (HikeId) -> Unit = {},
    onAddPlaceAt: (HikeId, GeoCoordinate) -> Unit = { _, _ -> },
    onOpenPhoto: (HikeId, String) -> Unit = { _, _ -> },
    onOpenPhotoDiscovery: (HikeId) -> Unit = {},
    onOpenWalkShare: (HikeId, String) -> Unit = { _, _ -> },
    weatherChip: @Composable (about: WeatherSubject) -> Unit = {},
    viewModel: HikeDetailViewModel = hiltViewModel<HikeDetailViewModel, HikeDetailViewModel.Factory>(
        key = hikeId.value
    ) { factory ->
        factory.create(hikeId.value)
    }
) {
    NavigateAfterWork(viewModel.deletedHikes, onHikeDeleted)
    NavigateAfterWork(viewModel.savedWalks) { onOpenWalkSummary(hikeId, it) }
    InteractionHapticsEffect(viewModel.haptics)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrubDistanceState = viewModel.scrubDistanceMeters.collectAsStateWithLifecycle()
    val titleDraft = viewModel.titleDraft.collectAsCurrentValue()
    ClockPreferenceEffect(viewModel::onClockPreferenceChanged)
    val saveRequest by viewModel.saveRequest.collectAsStateWithLifecycle()
    HikeSaveDocumentPicker(
        request = saveRequest,
        claimLaunch = viewModel::claimSaveDocumentLaunch,
        onResult = viewModel::onSaveDocumentResult,
        onLaunchFailed = viewModel::onSaveDocumentLaunchFailed
    )
    HikeDetailRouteEffects(
        hikeId = hikeId,
        uiState = uiState,
        locationRequests = viewModel.locationRequests,
        callbacks = buildDetailEffectCallbacks(
            viewModel = viewModel,
            onOpenWalkSummary = onOpenWalkSummary,
            onOpenPlace = onOpenPlace,
            onAddPlaceAt = onAddPlaceAt,
            onOpenPhoto = onOpenPhoto
        )
    )

    HikeDetailScreen(
        uiState = uiState,
        mapActions = mapActions,
        scrubDistanceProvider = { scrubDistanceState.value },
        onScrubDistance = viewModel::onScrubDistance,
        onBack = onBack,
        onZoomToRoute = {
            onCollapseSheet()
            viewModel.onZoomToRoute()
        },
        onShareAction = viewModel::onShareAction,
        onArchivePromptAction = viewModel::onArchivePromptAction,
        onGpxLimitPromptChoice = viewModel::onGpxLimitPromptChoice,
        watchSend = viewModel.watchSendControl,
        link = viewModel.linkControl,
        onOpenRouteStyle = { onOpenRouteStyle(hikeId) },
        onOpenRouteEdit = { onOpenRouteEdit(hikeId) },
        weatherChip = weatherChip,
        onStartRename = viewModel::onStartRename,
        titleDraft = titleDraft,
        onTitleDraftChange = viewModel::onTitleDraftChange,
        onCommitRename = viewModel::onCommitRename,
        onCancelRename = viewModel::onCancelRename,
        onRequestDelete = viewModel::onRequestDelete,
        onConfirmDelete = viewModel::onConfirmDelete,
        onCancelDelete = viewModel::onCancelDelete,
        modifier = modifier,
        walkProgressFlow = viewModel.walkProgress,
        activeSecondsProvider = viewModel::walkActiveSeconds,
        onDismissMessages = viewModel::onDismissMessages,
        onControlSaveAction = viewModel::onControlSaveAction,
        onOfflineAction = viewModel::onOfflineAction,
        onWalkAction = { action -> viewModel.onWalkAction(action, onOpenWalkShare, onOpenWalkSummary) },
        onPlaceAction = { action ->
            when (action) {
                is HikePlaceAction.OpenPlace -> onOpenPlace(hikeId, action.placeId)
                is HikePlaceAction.SetShowPlacePins -> viewModel.onSetShowPlacePins(action.enabled)
                HikePlaceAction.OpenPlacesAround -> onOpenPlacesAround(hikeId)
                HikePlaceAction.AddPlaceOnMap -> viewModel.onRequestAddPlace()
            }
        },
        onPhotoAction = { action ->
            when (action) {
                is HikePhotoAction.OpenPhoto -> onOpenPhoto(hikeId, action.photoId)
                HikePhotoAction.OpenPhotoDiscovery -> onOpenPhotoDiscovery(hikeId)
                HikePhotoAction.TakePhoto -> viewModel.onTakePhoto()
                HikePhotoAction.AddPhotosFromLibrary -> viewModel.onAddPhotosFromLibrary()
                HikePhotoAction.RetryMissingCommunityPhotos -> viewModel.onRetryMissingCommunityPhotos()
            }
        },
        loadPhotoThumbnailBytes = viewModel::loadPhotoThumbnailBytes
    )
}

private fun buildDetailEffectCallbacks(
    viewModel: HikeDetailViewModel,
    onOpenWalkSummary: (HikeId, String) -> Unit,
    onOpenPlace: (HikeId, String) -> Unit,
    onAddPlaceAt: (HikeId, GeoCoordinate) -> Unit,
    onOpenPhoto: (HikeId, String) -> Unit
): HikeDetailEffectCallbacks = HikeDetailEffectCallbacks(
    onShareSheetOpened = viewModel::onShareSheetOpened,
    onPermissionResult = { fine, coarse ->
        viewModel.onWalkAction(HikeWalkAction.PermissionResult(fine, coarse), onOpenWalkSummary = onOpenWalkSummary)
    },
    onConsumeEndedWalk = viewModel::onConsumeEndedWalk,
    onConsumePendingOpenPlace = viewModel::consumePendingOpenPlace,
    onConsumePendingAddPlaceCoordinate = viewModel::consumePendingAddPlaceCoordinate,
    onConsumePendingOpenPhoto = viewModel::consumePendingOpenPhoto,
    onOpenWalkSummary = onOpenWalkSummary,
    onOpenPlace = onOpenPlace,
    onAddPlaceAt = onAddPlaceAt,
    onOpenPhoto = onOpenPhoto
)

private data class HikeDetailEffectCallbacks(
    val onShareSheetOpened: (Boolean) -> Unit,
    val onPermissionResult: (Boolean, Boolean) -> Unit,
    val onConsumeEndedWalk: (String) -> Unit,
    val onConsumePendingOpenPlace: () -> Unit,
    val onConsumePendingAddPlaceCoordinate: () -> Unit,
    val onConsumePendingOpenPhoto: () -> Unit,
    val onOpenWalkSummary: (HikeId, String) -> Unit,
    val onOpenPlace: (HikeId, String) -> Unit,
    val onAddPlaceAt: (HikeId, GeoCoordinate) -> Unit,
    val onOpenPhoto: (HikeId, String) -> Unit
)

@Composable
private fun HikeDetailRouteEffects(
    hikeId: HikeId,
    uiState: HikeDetailUiState,
    locationRequests: PreciseLocationRequests,
    callbacks: HikeDetailEffectCallbacks
) {
    val context = LocalContext.current
    val shareSheetTitle = stringResource(R.string.hike_detail_share_sheet_title)
    PreciseLocationRequestEffect(requests = locationRequests, onAnswered = callbacks.onPermissionResult)
    LaunchedEffect(uiState.share.ready) {
        val prepared = uiState.share.ready ?: return@LaunchedEffect
        callbacks.onShareSheetOpened(HikeShareSheet.open(context, prepared, shareSheetTitle))
    }
    LaunchedEffect(uiState.walkSession.lastEndedWalk) {
        val ended = uiState.walkSession.lastEndedWalk ?: return@LaunchedEffect
        // An explicit End publishes the session before its caller gets the result. That caller
        // owns navigation (summary or recording), so opening here too can undo Back.
        if (ended.hikeId == hikeId && ended.endReason != TrailWalkEndReason.ENDED) {
            callbacks.onConsumeEndedWalk(ended.id)
            callbacks.onOpenWalkSummary(hikeId, ended.id)
        }
    }
    LaunchedEffect(uiState.pendingOpenPlaceId) {
        val placeId = uiState.pendingOpenPlaceId ?: return@LaunchedEffect
        callbacks.onConsumePendingOpenPlace()
        callbacks.onOpenPlace(hikeId, placeId)
    }
    LaunchedEffect(uiState.pendingAddPlaceCoordinate) {
        val coordinate = uiState.pendingAddPlaceCoordinate ?: return@LaunchedEffect
        callbacks.onConsumePendingAddPlaceCoordinate()
        callbacks.onAddPlaceAt(hikeId, coordinate)
    }
    LaunchedEffect(uiState.pendingOpenPhotoId) {
        val photoId = uiState.pendingOpenPhotoId ?: return@LaunchedEffect
        callbacks.onConsumePendingOpenPhoto()
        callbacks.onOpenPhoto(hikeId, photoId)
    }
}

/**
 * Stateless hike detail screen used by runtime, previews, screenshot tests, and unit UI tests.
 * [titleDraft] supplies the live text independently of the rest of the hike.
 */
@Composable
@Suppress("LongMethod") // One argument per list callback; splitting would only scatter the wiring.
fun HikeDetailScreen(
    uiState: HikeDetailUiState,
    scrubDistanceProvider: () -> Double,
    onScrubDistance: (Double) -> Unit,
    onBack: () -> Unit,
    onZoomToRoute: () -> Unit,
    onShareAction: (HikeShareAction) -> Unit,
    onOpenRouteStyle: () -> Unit,
    onStartRename: () -> Unit,
    onTitleDraftChange: (String) -> Unit,
    onCommitRename: () -> Unit,
    onCancelRename: () -> Unit,
    onRequestDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    modifier: Modifier = Modifier,
    titleDraft: () -> String = { uiState.titleDraft },
    mapActions: HikeDetailMapActions? = null,
    onOpenRouteEdit: () -> Unit = {},
    weatherChip: @Composable (about: WeatherSubject) -> Unit = {},
    walkProgressFlow: StateFlow<TrailWalkProgressState> = EmptyWalkProgressFlow,
    activeSecondsProvider: () -> Double = { 0.0 },
    onDismissMessages: () -> Unit = {},
    onControlSaveAction: (HikeControlSaveAction) -> Unit = {},
    onArchivePromptAction: (HikeArchivePromptAction) -> Unit = {},
    onGpxLimitPromptChoice: (Boolean) -> Unit = {},
    onOfflineAction: (HikeOfflineAction) -> Unit = {},
    onWalkAction: (HikeWalkAction) -> Unit = {},
    onPlaceAction: (HikePlaceAction) -> Unit = {},
    onPhotoAction: (HikePhotoAction) -> Unit = {},
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray? = { null },
    watchSend: HikeWatchSendControl = HikeWatchSendControl.None,
    zoneId: ZoneId = rememberCurrentZone(),
    is24Hour: Boolean = rememberIs24HourClock(),
    link: HikeLinkControl = HikeLinkControl.None
) {
    val hike = uiState.hike
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    // Read out here: a lambda holding the whole state would be a new one each time any of it changed.
    val walkToggle = uiState.walkToggle
    val headerIndex = if (uiState.showsOverview) 1 else 0

    Column(modifier = modifier.fillMaxSize()) {
        HikeDetailTopBar(
            uiState = uiState,
            mapActions = mapActions,
            sheetActions = uiState.sheetContextActions(onPlaceAction, onPhotoAction),
            onBack = onBack,
            onToggleWalk = { onWalkAction(walkToggle) },
            weatherChip = weatherChip
        )
        if (uiState.isWalkingThisHike && uiState.walkSession.isJunctionWarningsEnabled) {
            JunctionWarningsNotice(
                speechStatus = uiState.walkSession.junctionSpeechStatus,
                coverage = uiState.walkSession.junctionCoverage,
                onRetrySpeech = { onWalkAction(HikeWalkAction.RetryJunctionSpeech) },
                modifier = Modifier.padding(horizontal = DetailHorizontalPadding, vertical = 4.dp)
            )
        }
        DetailStatusBanners(uiState = uiState, onDismiss = onDismissMessages)
        if (uiState.failedControlSaves.isNotEmpty()) {
            HikeControlSaveBanner(
                failedControls = uiState.failedControlSaves.keys,
                onRetry = { onControlSaveAction(uiState.controlSaveAction(HikeControlSaveButton.RETRY)) },
                onDismiss = { onControlSaveAction(uiState.controlSaveAction(HikeControlSaveButton.DISMISS)) }
            )
        }
        if (hike == null && uiState.isLoaded) {
            if (uiState.isLibraryUnavailable) {
                LibraryUnavailableBody(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(DetailHorizontalPadding)
                )
            } else {
                MissingHikeState(modifier = Modifier.weight(1f))
            }
        } else if (hike != null) {
            HikeDetailContentList(
                uiState = uiState,
                titleDraft = titleDraft,
                zoneId = zoneId,
                is24Hour = is24Hour,
                listState = listState,
                callbacks = DetailListCallbacks(
                    scrubDistanceProvider = scrubDistanceProvider,
                    walkProgressFlow = walkProgressFlow,
                    activeSecondsProvider = activeSecondsProvider,
                    onScrubDistance = onScrubDistance,
                    onZoomToRoute = onZoomToRoute,
                    onShareAction = onShareAction,
                    watchSend = watchSend,
                    link = link,
                    onOpenOfflineDialog = { onOfflineAction(HikeOfflineAction.OpenDialog) },
                    onDeleteKeptTiles = { onOfflineAction(HikeOfflineAction.DeleteKeptTiles) },
                    onOpenRouteStyle = onOpenRouteStyle,
                    onOpenRouteEdit = onOpenRouteEdit,
                    onStartRename = {
                        onStartRename()
                        coroutineScope.launch { listState.animateScrollToItem(headerIndex) }
                    },
                    onTitleDraftChange = onTitleDraftChange,
                    onCommitRename = onCommitRename,
                    onCancelRename = onCancelRename,
                    onRequestDelete = onRequestDelete,
                    onWalkAction = onWalkAction,
                    onPlaceAction = onPlaceAction,
                    onPhotoAction = onPhotoAction,
                    loadPhotoThumbnailBytes = loadPhotoThumbnailBytes
                ),
                modifier = Modifier.weight(1f)
            )
        }
    }

    uiState.gpxLimitPrompt?.let { target ->
        HikeGpxLimitDialog(target = target, onChoice = onGpxLimitPromptChoice)
    }
    HikeDetailDialogs(
        uiState = uiState,
        link = link,
        onConfirmDelete = onConfirmDelete,
        onCancelDelete = onCancelDelete,
        onArchivePromptAction = onArchivePromptAction,
        onOfflineAction = onOfflineAction,
        onWalkAction = onWalkAction
    )
}

@Composable
private fun HikeDetailDialogs(
    uiState: HikeDetailUiState,
    link: HikeLinkControl,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    onArchivePromptAction: (HikeArchivePromptAction) -> Unit,
    onOfflineAction: (HikeOfflineAction) -> Unit,
    onWalkAction: (HikeWalkAction) -> Unit
) {
    val hike = uiState.hike
    if (uiState.showDeleteDialog && hike != null) {
        val linkState by link.state.collectAsStateWithLifecycle()
        DeleteHikeConfirmationDialog(
            hikeTitle = hike.displayTitle,
            hasLink = linkState.hasLink,
            driveSyncEnabled = uiState.driveSyncEnabled,
            onConfirm = onConfirmDelete,
            onDismiss = onCancelDelete
        )
    }
    uiState.archivePhotosPrompt?.let { prompt ->
        HikeArchivePhotosPromptDialog(
            prompt = prompt,
            onAction = onArchivePromptAction
        )
    }
    if (uiState.offlineCoverage.showDialog && uiState.offlineCoverage.canOpenDialog) {
        HikeOfflineCountryDialog(
            coverage = uiState.offlineCoverage,
            onDownloadCountry = { onOfflineAction(HikeOfflineAction.Download(it)) },
            onRetryCountry = { onOfflineAction(HikeOfflineAction.Retry(it)) },
            onCancelCountry = { onOfflineAction(HikeOfflineAction.Cancel(it)) },
            onDismiss = { onOfflineAction(HikeOfflineAction.DismissDialog) }
        )
    }
    if (uiState.showEndWalkDialog) {
        EndWalkConfirmationDialog(
            distanceUnit = uiState.distanceUnit,
            onConfirm = { onWalkAction(HikeWalkAction.ConfirmEndWalk) },
            onDismiss = { onWalkAction(HikeWalkAction.CancelEndWalk) }
        )
    }
    if (uiState.showEndWalkRefusedDialog) {
        EndWalkRefusedDialog(
            onDismiss = { onWalkAction(HikeWalkAction.DismissEndRefused) }
        )
    }
    if (uiState.showStartWalkRefusedDialog) {
        StartWalkRefusedDialog(
            onDismiss = { onWalkAction(HikeWalkAction.DismissStartRefused) }
        )
    }
}

/**
 * What the list's sections call. [Immutable] so that a lambda written around it is kept while the
 * callbacks stay equal: the holder is built on every pass, and [walkProgressFlow], an interface,
 * would otherwise have it compared by identity, and each section handed such a lambda run again.
 */
@Immutable
private data class DetailListCallbacks(
    val scrubDistanceProvider: () -> Double,
    val walkProgressFlow: StateFlow<TrailWalkProgressState>,
    val activeSecondsProvider: () -> Double,
    val onScrubDistance: (Double) -> Unit,
    val onZoomToRoute: () -> Unit,
    val onShareAction: (HikeShareAction) -> Unit,
    val watchSend: HikeWatchSendControl,
    val link: HikeLinkControl,
    val onOpenOfflineDialog: () -> Unit,
    val onDeleteKeptTiles: () -> Unit,
    val onOpenRouteStyle: () -> Unit,
    val onOpenRouteEdit: () -> Unit,
    val onStartRename: () -> Unit,
    val onTitleDraftChange: (String) -> Unit,
    val onCommitRename: () -> Unit,
    val onCancelRename: () -> Unit,
    val onRequestDelete: () -> Unit,
    val onWalkAction: (HikeWalkAction) -> Unit,
    val onPlaceAction: (HikePlaceAction) -> Unit,
    val onPhotoAction: (HikePhotoAction) -> Unit,
    val loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray?
)

@Composable
private fun HikeDetailContentList(
    uiState: HikeDetailUiState,
    titleDraft: () -> String,
    zoneId: ZoneId,
    is24Hour: Boolean,
    listState: LazyListState,
    callbacks: DetailListCallbacks,
    modifier: Modifier = Modifier
) {
    val hike = uiState.hike ?: return
    ShowRouteOverviewWhenWalkStarts(uiState, listState)
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
        contentPadding = PaddingValues(
            start = DetailHorizontalPadding,
            end = DetailHorizontalPadding,
            bottom = DetailSectionSpacing
        ),
        verticalArrangement = Arrangement.spacedBy(DetailSectionSpacing)
    ) {
        // Keep one stable first item. Inserting a card before the chart would leave the list
        // anchored on the chart and hide progress and End Hike when the walk starts.
        if (uiState.showsOverview) {
            item(key = "elevation") {
                Column(verticalArrangement = Arrangement.spacedBy(DetailSectionSpacing)) {
                    if (uiState.isWalkingThisHike) ActiveWalk(uiState, callbacks)
                    if (hike.route.size > 1) HikeRouteOverview(uiState, callbacks)
                }
            }
        }
        item(key = "header") {
            HikeDetailHeader(
                hike = hike,
                shape = uiState.shape,
                statistics = uiState.statistics,
                zoneId = zoneId,
                is24Hour = is24Hour,
                isRenaming = uiState.isRenaming,
                titleDraft = titleDraft,
                onTitleDraftChange = callbacks.onTitleDraftChange,
                onCommitRename = callbacks.onCommitRename,
                onCancelRename = callbacks.onCancelRename
            )
        }
        item(key = "segment_tabs") {
            HikeDetailSegmentRow(
                selectedTab = uiState.selectedTab,
                onSelectTab = { callbacks.onWalkAction(HikeWalkAction.SelectTab(it)) }
            )
        }
        if (uiState.isWalkingOtherHike) {
            item(key = "other_walk_notice") {
                WalkOtherHikeNotice(otherHikeTitle = uiState.walkSession.walkedHikeTitle)
            }
        } else if (uiState.selectedTab == HikeDetailTab.HISTORY && uiState.isWalkingThisHike) {
            item(key = "active_walk") { ActiveWalk(uiState, callbacks) }
        }
        when (uiState.selectedTab) {
            HikeDetailTab.DETAILS -> addDetailTabItems(uiState = uiState, callbacks = callbacks)
            HikeDetailTab.HISTORY -> addHistoryTabItems(
                uiState = uiState,
                onOpenWalkSummary = { walkId -> callbacks.onWalkAction(HikeWalkAction.OpenWalkSummary(walkId)) }
            )
        }
    }
}

private val HikeDetailUiState.showsOverview: Boolean
    get() = selectedTab == HikeDetailTab.DETAILS && (isWalkingThisHike || (hike?.route?.size ?: 0) > 1)

@Composable
private fun ActiveWalk(uiState: HikeDetailUiState, callbacks: DetailListCallbacks) {
    val hike = uiState.hike ?: return
    HikeActiveWalkCard(
        phase = uiState.walkSession.phase ?: return,
        isLocationOff = uiState.walkSession.isLocationOff,
        tintHex = hike.tintHex,
        distanceUnit = uiState.distanceUnit,
        walkProgressFlow = callbacks.walkProgressFlow,
        activeSecondsProvider = callbacks.activeSecondsProvider,
        onRequestEndWalk = { callbacks.onWalkAction(HikeWalkAction.RequestEndWalk) }
    )
}

private fun LazyListScope.addDetailTabItems(uiState: HikeDetailUiState, callbacks: DetailListCallbacks) {
    val hike = uiState.hike ?: return
    item(key = "actions") {
        // As with headerIndex: the lambda below holds the walk it shares, not the whole state.
        val latestWalkId = uiState.latestWalkId
        HikeDetailActionsRow(
            onZoomToRoute = callbacks.onZoomToRoute,
            onShareAction = callbacks.onShareAction,
            // Place markers from a GPX file are not photographs an archive could carry.
            hasPhotos = uiState.orderedPhotos.any { !it.recordsPlaceOnly },
            isPreparingShare = uiState.share.preparing != null || uiState.isPreparingDocument,
            offlineCoverage = uiState.offlineCoverage,
            onOpenOfflineDialog = callbacks.onOpenOfflineDialog,
            canSharePicture = latestWalkId != null,
            onSharePicture = { latestWalkId?.let { callbacks.onWalkAction(HikeWalkAction.OpenWalkShare(it)) } },
            watchSend = callbacks.watchSend,
            canShareLink = hike.route.size > 1,
            link = callbacks.link
        )
    }
    item(key = "follow_trail") {
        val generation = uiState.hikeGeneration
        HikeFollowTrailCard(
            enabled = uiState.isFollowTrailShownOn,
            onToggle = { enabled -> callbacks.onWalkAction(HikeWalkAction.SetAutoFollow(enabled, generation)) }
        )
    }
    item(key = "headline_stats") {
        HikeHeadlineStatsStrip(
            hike = hike,
            statistics = uiState.statistics,
            distanceUnit = uiState.distanceUnit
        )
    }
    item(key = "photos") {
        HikeDetailPhotosSection(
            photos = uiState.orderedPhotos,
            isSearchingCommonsPhotos = uiState.isSearchingCommonsPhotos,
            anchoredPhotoCount = uiState.anchoredPhotoCount,
            canMatchPhotos = uiState.canMatchPhotos,
            missingCommunityPhotoCount = uiState.missingCommunityPhotoCount,
            isRetryingCommunityPhotos = uiState.isRetryingCommunityPhotos,
            loadThumbnailBytes = callbacks.loadPhotoThumbnailBytes,
            onPhotoAction = callbacks.onPhotoAction
        )
    }
    addDetailSecondaryItems(uiState = uiState, callbacks = callbacks)
}

@Composable
private fun HikeRouteOverview(uiState: HikeDetailUiState, callbacks: DetailListCallbacks) {
    val hike = uiState.hike ?: return
    // A just-saved trace that needs review must say so even in the half-height sheet.
    val routeEdit = hike.routeEdit
    if (routeEdit != null && routeEdit.isOwedALook) {
        HikeRouteCheckNoticeCard(
            routeEdit = routeEdit,
            distanceUnit = uiState.distanceUnit,
            onClick = callbacks.onOpenRouteEdit
        )
    }
    val profile = uiState.profile
    if (profile != null && profile.samples.size > 1) {
        ElevationProfileChart(
            profile = profile,
            distanceUnit = uiState.distanceUnit,
            tintHex = hike.tintHex,
            scrubDistanceProvider = callbacks.scrubDistanceProvider,
            onScrubDistance = callbacks.onScrubDistance,
            shading = uiState.chartShading
        )
    } else {
        ElevationPlaceholderCard(
            tintHex = hike.tintHex,
            isReading = uiState.isReadingElevation
        )
    }
}

private fun LazyListScope.addHistoryTabItems(uiState: HikeDetailUiState, onOpenWalkSummary: (String) -> Unit) {
    val hike = uiState.hike ?: return
    if (uiState.walks.isEmpty()) {
        item(key = "walk_history_empty") {
            WalkHistoryEmptyCard()
        }
    } else {
        items(items = uiState.walks, key = { it.id }) { walk ->
            WalkHistoryRow(
                walk = walk,
                tintHex = hike.tintHex,
                onClick = { onOpenWalkSummary(walk.id) }
            )
        }
    }
}

private fun LazyListScope.addDetailSecondaryItems(uiState: HikeDetailUiState, callbacks: DetailListCallbacks) {
    val hike = uiState.hike ?: return
    val statistics = uiState.statistics
    val distanceUnit = uiState.distanceUnit
    item(key = "about") {
        HikeAboutCard(hike = hike)
    }
    if (uiState.placeRows.isNotEmpty() || uiState.canSearchPlaces) {
        item(key = "places") {
            HikeDetailPlacesSection(
                placeRows = uiState.placeRows,
                showsPlacePins = uiState.showsPlacePins,
                canSearchPlaces = uiState.canSearchPlaces,
                distanceUnit = distanceUnit,
                onPlaceAction = callbacks.onPlaceAction
            )
        }
    }
    uiState.surfaceBreakdown?.takeUnless { it.isEmpty }?.let { breakdown ->
        item(key = "surface") {
            TrailSurfaceSection(breakdown = breakdown, distanceUnit = distanceUnit)
        }
    }
    uiState.difficultyBreakdown?.takeUnless { it.isEmpty }?.let { breakdown ->
        item(key = "difficulty") {
            TrailDifficultySection(breakdown = breakdown, distanceUnit = distanceUnit)
        }
    }
    if (uiState.routeSegments.size > 1) {
        item(key = "segments") {
            HikeSegmentList(segments = uiState.routeSegments, distanceUnit = distanceUnit)
        }
    }
    if (statistics != null) {
        item(key = "statistics") {
            HikeStatisticsCard(statistics = statistics, distanceUnit = distanceUnit)
        }
    }
    item(key = "on_map") {
        HikeOnMapCard(
            hike = hike,
            mapChrome = uiState.mapChrome,
            onOpenRouteStyle = callbacks.onOpenRouteStyle,
            keptTiles = uiState.keptTiles,
            onDeleteKeptTiles = callbacks.onDeleteKeptTiles
        )
    }
    item(key = "closing_actions") {
        HikeClosingActionsCard(
            onStartRename = callbacks.onStartRename,
            onRequestDelete = callbacks.onRequestDelete,
            showEditRoute = hike.route.size > 1,
            onOpenRouteEdit = callbacks.onOpenRouteEdit
        )
    }
}

@Composable
private fun HikeDetailError.message(): String = when (this) {
    HikeDetailError.RENAME_FAILED -> stringResource(R.string.hikes_save_failed_error)
    HikeDetailError.DELETE_FAILED -> stringResource(R.string.hikes_delete_failed_error)
    HikeDetailError.EXPORT_UNREADABLE -> stringResource(R.string.shared_hike_unreadable_title)
    HikeDetailError.EXPORT_FAILED -> stringResource(R.string.hikes_export_failed_error)
    HikeDetailError.EXPORT_EXPIRED -> stringResource(R.string.hikes_export_expired_error)
    HikeDetailError.SHARE_FAILED -> stringResource(R.string.hikes_share_failed_error)
    HikeDetailError.ARCHIVE_TOO_LARGE -> stringResource(R.string.hikes_archive_too_large_error)
    HikeDetailError.KEPT_TILES_DELETE_FAILED ->
        stringResource(R.string.hike_detail_delete_offline_tiles_failed)
    HikeDetailError.COMMUNITY_PHOTOS_RETRY_FAILED ->
        stringResource(CoreUiR.string.community_photos_retry_failed)
}

@Composable
private fun DetailStatusBanners(uiState: HikeDetailUiState, onDismiss: () -> Unit) {
    val errorMessage = uiState.actionError?.message() ?: when (uiState.walkSession.permissionIssue) {
        TrailWalkPermissionIssue.LOCATION_DENIED ->
            stringResource(R.string.walk_error_location_denied)
        TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED ->
            stringResource(R.string.walk_error_precise_location_required)
        TrailWalkPermissionIssue.LOCATION_UNAVAILABLE ->
            stringResource(R.string.walk_error_location_unavailable)
        else -> null
    }
    if (errorMessage != null) {
        StatusBannerSurface(
            message = errorMessage,
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            onDismiss = onDismiss,
            failureCount = uiState.failureCount,
            modifier = Modifier.testTag(OpenHikesTestTags.HIKE_ACTION_ERROR)
        )
    } else if (uiState.exportSuccess) {
        StatusBannerSurface(
            message = stringResource(R.string.hikes_export_success_message),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            onDismiss = onDismiss
        )
    }
}

/**
 * What became of an action, with a way to dismiss it. TalkBack reads [message] out as it appears,
 * and again when the same action fails again, which a new [failureCount] tells.
 */
@Composable
private fun StatusBannerSurface(
    message: String,
    containerColor: Color,
    contentColor: Color,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    failureCount: Int = 0
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(BannerCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = DetailHorizontalPadding, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier
                    .weight(1f)
                    .announced(occurrence = failureCount)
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
private fun MissingHikeState(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(DetailHorizontalPadding)
    ) {
        Text(
            text = stringResource(R.string.hike_detail_not_found),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
