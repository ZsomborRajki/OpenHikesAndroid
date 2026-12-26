package app.openhikes.feature.places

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.components.LibraryUnavailableBody
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderFilledActionEndPadding
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.collectAsCurrentValue
import app.openhikes.core.ui.components.labelRes
import app.openhikes.core.ui.components.rememberDisplayName
import app.openhikes.core.ui.components.rememberTypedText
import app.openhikes.core.ui.format.ClockPreferenceEffect
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import app.openhikes.core.ui.link.rememberLinkOpener
import app.openhikes.core.ui.navigation.HoldBackWhileBusy
import app.openhikes.core.ui.navigation.RouteBackHandler
import app.openhikes.core.ui.testing.OpenHikesTestTags

@Composable
private fun HoldPlaceEdit(
    uiState: HikePlaceDetailUiState,
    isBackRequested: Boolean,
    editName: () -> String,
    editNote: () -> String,
    onBack: () -> Unit,
    onBackRequestTaken: () -> Unit
) {
    val place = uiState.row?.place
    val waiting = when {
        !uiState.isLoaded -> true
        place == null -> !uiState.isLibraryUnavailable
        else -> uiState.isSavingEdit
    }
    val changed = if (isBackRequested && uiState.isEditing && place != null) {
        editName() != place.name || editNote() != place.note || uiState.editSymbol != place.symbolKind
    } else {
        false
    }
    HoldBackWhileBusy(
        isBusy = isBackRequested && waiting,
        hasQuestion = uiState.showRemoveDialog || uiState.showSaveRefusal || uiState.showShareFailure,
        hasChanges = changed,
        isBackRequested = isBackRequested,
        onBack = onBack,
        onBackRequestTaken = onBackRequestTaken
    )
}

@Suppress("LongParameterList")
@Composable
fun HikePlaceDetailRoute(
    hikeId: HikeId,
    placeId: String,
    onBack: () -> Unit,
    onOpenPlace: (String) -> Unit,
    onCollapseSheet: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenPhoto: (String) -> Unit = {},
    isBackRequested: Boolean = false,
    onBackRequestTaken: () -> Unit = {},
    viewModel: HikePlaceDetailViewModel = hiltViewModel<HikePlaceDetailViewModel, HikePlaceDetailViewModel.Factory>(
        key = "${hikeId.value}:$placeId"
    ) { factory ->
        factory.create(hikeId.value, placeId)
    },
    openShareSheet: (android.content.Context, PendingPlaceShare) -> Boolean = ::sharePlace
) {
    InteractionHapticsEffect(viewModel.pinHaptics)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val editName = viewModel.editName.collectAsCurrentValue()
    val editNote = viewModel.editNote.collectAsCurrentValue()
    HoldPlaceEdit(uiState, isBackRequested, editName, editNote, onBack, onBackRequestTaken)
    ClockPreferenceEffect(viewModel::onClockPreferenceChanged)
    val context = LocalContext.current
    val openLink = rememberLinkOpener()

    LaunchedEffect(uiState.isLoaded, uiState.row) {
        if (uiState.isLoaded && uiState.row == null && !uiState.isLibraryUnavailable) {
            onBack()
        }
    }

    LaunchedEffect(uiState.pendingOpenPlaceId) {
        val nextPlaceId = uiState.pendingOpenPlaceId ?: return@LaunchedEffect
        viewModel.consumeOpenPlace()
        onOpenPlace(nextPlaceId)
    }

    LaunchedEffect(uiState.pendingOpenPhotoId) {
        val photoId = uiState.pendingOpenPhotoId ?: return@LaunchedEffect
        viewModel.consumeOpenPhoto()
        onOpenPhoto(photoId)
    }

    LaunchedEffect(uiState.pendingShare) {
        if (uiState.pendingShare == null) return@LaunchedEffect
        val pending = viewModel.claimShare() ?: return@LaunchedEffect
        viewModel.onShareSheetResult(openShareSheet(context, pending))
    }

    HikePlaceDetailScreen(
        uiState = uiState,
        onBack = onBack,
        onShowOnMap = {
            onCollapseSheet()
            viewModel.onShowOnMap()
        },
        onShare = viewModel::onRequestShare,
        onStartEdit = viewModel::onStartEdit,
        onEditNameChange = viewModel::onEditNameChange,
        onEditSymbolChange = viewModel::onEditSymbolChange,
        onEditNoteChange = viewModel::onEditNoteChange,
        onSaveEdit = viewModel::onSaveEdit,
        onCancelEdit = viewModel::onCancelEdit,
        editNameProvider = editName,
        editNoteProvider = editNote,
        onRequestRemove = viewModel::onRequestRemove,
        onConfirmRemove = viewModel::onConfirmRemove,
        onCancelRemove = viewModel::onCancelRemove,
        onDismissSaveRefusal = viewModel::onDismissSaveRefusal,
        onDismissShareFailure = viewModel::onDismissShareFailure,
        onOpenUrl = openLink,
        onTakePhoto = viewModel::onTakePhoto,
        onAddPhotos = viewModel::onAddPhotos,
        onOpenPhoto = onOpenPhoto,
        loadPhotoThumbnailBytes = viewModel::loadPhotoThumbnailBytes,
        modifier = modifier
    )
}

@Suppress("LongParameterList")
@Composable
fun HikePlaceDetailScreen(
    uiState: HikePlaceDetailUiState,
    onBack: () -> Unit,
    onShowOnMap: () -> Unit,
    onShare: (String) -> Unit,
    onStartEdit: () -> Unit,
    onEditNameChange: (String) -> Unit,
    onEditSymbolChange: (TrailPlaceSymbol?) -> Unit,
    onEditNoteChange: (String) -> Unit,
    onSaveEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onRequestRemove: () -> Unit,
    onConfirmRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onDismissSaveRefusal: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    editNameProvider: () -> String = { "" },
    editNoteProvider: () -> String = { "" },
    onDismissShareFailure: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onAddPhotos: () -> Unit = {},
    onOpenPhoto: (String) -> Unit = {},
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray? = { null }
) {
    val row = uiState.row
    val title = row?.place?.rememberDisplayName().orEmpty()

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.HIKE_PLACE_SCREEN)
    ) {
        if (uiState.isEditing) {
            HikePlaceEditContent(
                nameProvider = editNameProvider,
                symbol = uiState.editSymbol,
                noteProvider = editNoteProvider,
                onNameChange = onEditNameChange,
                onSymbolChange = onEditSymbolChange,
                onNoteChange = onEditNoteChange,
                onSave = onSaveEdit,
                onCancel = onCancelEdit
            )
        } else {
            PlaceDetailTopBar(canEdit = row?.place?.isHikersOwn == true, onBack = onBack, onStartEdit = onStartEdit)
            if (row == null) {
                // Until the hike is read, an empty body: "Place not found" would flash before every place.
                if (uiState.isLibraryUnavailable) {
                    LibraryUnavailableBody(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(PlaceScreenPadding)
                    )
                } else if (uiState.isLoaded) {
                    PlaceDetailMissingState(modifier = Modifier.weight(1f))
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
            } else {
                HikePlaceDetailBody(
                    row = row,
                    title = title,
                    uiState = uiState,
                    onShowOnMap = onShowOnMap,
                    onShare = { onShare(title) },
                    onTakePhoto = onTakePhoto,
                    onAddPhotos = onAddPhotos,
                    onOpenPhoto = onOpenPhoto,
                    loadPhotoThumbnailBytes = loadPhotoThumbnailBytes,
                    onRequestRemove = onRequestRemove,
                    onOpenUrl = onOpenUrl,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    HikePlaceDetailDialogs(
        uiState = uiState,
        title = title,
        onConfirmRemove = onConfirmRemove,
        onCancelRemove = onCancelRemove,
        onDismissSaveRefusal = onDismissSaveRefusal,
        onDismissShareFailure = onDismissShareFailure
    )
}

@Composable
private fun PlaceDetailTopBar(canEdit: Boolean, onBack: () -> Unit, onStartEdit: () -> Unit) {
    SheetHeader(
        title = stringResource(R.string.places_screen_title_place),
        navigation = SheetHeaderNavigation.CLOSE,
        onNavigate = onBack,
        navigationTestTag = OpenHikesTestTags.HIKE_PLACE_BACK
    ) {
        if (canEdit) {
            IconButton(
                onClick = onStartEdit,
                modifier = Modifier
                    .defaultMinSize(minWidth = PlaceRowMinHeight, minHeight = PlaceRowMinHeight)
                    .testTag(OpenHikesTestTags.HIKE_PLACE_EDIT)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Edit),
                    contentDescription = stringResource(R.string.places_action_edit)
                )
            }
        }
    }
}

@Composable
private fun PlaceDetailMissingState(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(PlaceScreenPadding)
    ) {
        Text(
            text = stringResource(R.string.places_not_found),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun HikePlaceDetailBody(
    row: TrailPlaceRow,
    title: String,
    uiState: HikePlaceDetailUiState,
    onShowOnMap: () -> Unit,
    onShare: () -> Unit,
    onTakePhoto: () -> Unit,
    onAddPhotos: () -> Unit,
    onOpenPhoto: (String) -> Unit,
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onRequestRemove: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val place = row.place
    val subtitle = buildPlaceDetailSubtitle(row = row, distanceUnit = uiState.distanceUnit)

    Column(
        verticalArrangement = Arrangement.spacedBy(PlaceSectionSpacing),
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(PlaceScreenPadding)
    ) {
        PlaceHeaderRow(
            symbol = place.symbolKind,
            title = title,
            subtitle = subtitle,
            titleTestTag = OpenHikesTestTags.HIKE_PLACE_TITLE
        )
        PlaceDetailActionsRow(onShowOnMap = onShowOnMap, onShare = onShare)
        if (place.note.isNotBlank()) {
            Text(
                text = place.note,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(OpenHikesTestTags.HIKE_PLACE_NOTE)
            )
        }
        PlacePhotosSection(
            photos = uiState.placePhotos,
            loadThumbnailBytes = loadPhotoThumbnailBytes,
            onTakePhoto = onTakePhoto,
            onAddPhotos = onAddPhotos,
            onOpenPhoto = onOpenPhoto,
            cameraTag = OpenHikesTestTags.HIKE_PLACE_CAMERA,
            libraryTag = OpenHikesTestTags.HIKE_PLACE_LIBRARY,
            stripTag = OpenHikesTestTags.HIKE_PLACE_PHOTOS,
            showEmptyHint = true
        )
        TrailPlaceFactsAndLocationSection(
            facts = place.osm?.facts.orEmpty(),
            coordinate = place.coordinate,
            distanceUnit = uiState.distanceUnit,
            openStreetMapUrl = place.osm?.url,
            wikidataPlace = uiState.wikidataPlace,
            onOpenUrl = onOpenUrl
        )
        PlaceDetailRemoveButton(onRequestRemove = onRequestRemove)
    }
}

@Composable
private fun PlaceDetailActionsRow(onShowOnMap: () -> Unit, onShare: () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        FilledTonalButton(
            onClick = onShowOnMap,
            modifier = Modifier
                .weight(1f)
                .testTag(OpenHikesTestTags.HIKE_PLACE_SHOW_ON_MAP)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Map),
                contentDescription = null,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .size(18.dp)
            )
            Text(text = stringResource(R.string.places_action_show_on_map))
        }
        FilledTonalButton(
            onClick = onShare,
            modifier = Modifier
                .weight(1f)
                .testTag(OpenHikesTestTags.HIKE_PLACE_SHARE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Share),
                contentDescription = null,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .size(18.dp)
            )
            Text(text = stringResource(R.string.places_action_share))
        }
    }
}

@Composable
private fun PlaceDetailRemoveButton(onRequestRemove: () -> Unit) {
    TextButton(
        onClick = onRequestRemove,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = PlaceRowMinHeight)
            .testTag(OpenHikesTestTags.HIKE_PLACE_REMOVE)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Delete),
            contentDescription = null,
            modifier = Modifier
                .padding(end = 6.dp)
                .size(18.dp)
        )
        Text(text = stringResource(R.string.places_action_remove))
    }
}

@ReadOnlyComposable
@Composable
private fun buildPlaceDetailSubtitle(row: TrailPlaceRow, distanceUnit: app.openhikes.core.model.DistanceUnit): String {
    val place = row.place
    val kindLabel = if (place.name.isNotBlank()) {
        place.symbolKind?.let { stringResource(it.labelRes()) }
    } else {
        null
    }
    val alongText = row.anchor?.let {
        HikeMetricsFormatter.formatDistance(it.distanceAlongRouteMeters, distanceUnit)
    }
    val provenance = if (place.isHikersOwn) {
        stringResource(R.string.places_provenance_own)
    } else {
        stringResource(R.string.places_provenance_osm)
    }
    return listOfNotNull(kindLabel, alongText, provenance).joinToString(" · ")
}

@Suppress("LongParameterList")
@Composable
private fun HikePlaceDetailDialogs(
    uiState: HikePlaceDetailUiState,
    title: String,
    onConfirmRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onDismissSaveRefusal: () -> Unit,
    onDismissShareFailure: () -> Unit
) {
    if (uiState.showRemoveDialog) {
        AlertDialog(
            onDismissRequest = onCancelRemove,
            title = { Text(text = stringResource(R.string.places_remove_dialog_title, title)) },
            text = { Text(text = stringResource(R.string.places_remove_dialog_message)) },
            confirmButton = {
                TextButton(
                    onClick = onConfirmRemove,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .defaultMinSize(minHeight = PlaceRowMinHeight)
                        .testTag(OpenHikesTestTags.HIKE_PLACE_REMOVE_CONFIRM)
                ) {
                    Text(text = stringResource(R.string.places_action_remove))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelRemove,
                    modifier = Modifier.defaultMinSize(minHeight = PlaceRowMinHeight)
                ) {
                    Text(text = stringResource(R.string.places_action_cancel))
                }
            }
        )
    }
    if (uiState.showSaveRefusal) {
        PlaceSaveRefusalDialog(onDismiss = onDismissSaveRefusal)
    }
    if (uiState.showShareFailure) {
        PlaceShareFailureDialog(onDismiss = onDismissShareFailure)
    }
}

@Composable
private fun HikePlaceEditContent(
    nameProvider: () -> String,
    symbol: TrailPlaceSymbol?,
    noteProvider: () -> String,
    onNameChange: (String) -> Unit,
    onSymbolChange: (TrailPlaceSymbol?) -> Unit,
    onNoteChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    // System back leaves the edit the way the header's arrow does, rather than closing the place.
    RouteBackHandler(onBack = onCancel)
    Column(modifier = Modifier.fillMaxSize()) {
        HikePlaceEditTopBar(onCancel = onCancel, onSave = onSave)
        Column(
            verticalArrangement = Arrangement.spacedBy(PlaceSectionSpacing),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(PlaceScreenPadding)
        ) {
            PlaceSectionCard(title = stringResource(R.string.places_section_details)) {
                HikePlaceNameField(nameProvider = nameProvider, symbol = symbol, onNameChange = onNameChange)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TrailPlaceKindPickerRow(selected = symbol, onSelect = onSymbolChange)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HikePlaceNoteField(noteProvider = noteProvider, onNoteChange = onNoteChange)
            }
        }
    }
}

/** Reads the name itself, so a key typed runs this field and not the screen around it. */
@Composable
private fun HikePlaceNameField(nameProvider: () -> String, symbol: TrailPlaceSymbol?, onNameChange: (String) -> Unit) {
    val placeholder = if (symbol != null) {
        stringResource(symbol.labelRes())
    } else {
        stringResource(app.openhikes.core.ui.R.string.place_unnamed_fallback)
    }
    PlaceTextField(
        typed = rememberTypedText(nameProvider, onNameChange),
        namePlaceholder = placeholder,
        tag = OpenHikesTestTags.HIKE_PLACE_NAME_FIELD
    )
}

/** Reads the note itself, as [HikePlaceNameField] does the name. */
@Composable
private fun HikePlaceNoteField(noteProvider: () -> String, onNoteChange: (String) -> Unit) {
    PlaceTextField(typed = rememberTypedText(noteProvider, onNoteChange), tag = OpenHikesTestTags.HIKE_PLACE_NOTE_FIELD)
}

/**
 * Editing a place is a step with its own outcome, so it leaves by a Back arrow, still announced as
 * *Cancel* because it discards the edit, with *Save* at the trailing edge, as on the new-place form.
 */
@Composable
private fun HikePlaceEditTopBar(onCancel: () -> Unit, onSave: () -> Unit) {
    SheetHeader(
        title = stringResource(R.string.places_screen_title_edit_place),
        navigation = SheetHeaderNavigation.BACK,
        onNavigate = onCancel,
        navigationTestTag = OpenHikesTestTags.HIKE_PLACE_EDIT_CANCEL,
        navigationDescription = stringResource(R.string.places_action_cancel)
    ) {
        Button(
            onClick = onSave,
            modifier = Modifier
                .padding(end = SheetHeaderFilledActionEndPadding)
                .testTag(OpenHikesTestTags.HIKE_PLACE_SAVE)
        ) {
            Text(text = stringResource(R.string.places_action_save))
        }
    }
}
