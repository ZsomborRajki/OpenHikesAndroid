package app.openhikes.feature.places

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.CameraCaptureTempStore
import app.openhikes.core.map.CameraCaptureTarget
import app.openhikes.core.map.rememberCameraCaptureLauncher
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderFilledActionEndPadding
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.collectAsCurrentValue
import app.openhikes.core.ui.components.labelRes
import app.openhikes.core.ui.components.rememberTypedText
import app.openhikes.core.ui.navigation.HoldBackWhileBusy
import app.openhikes.core.ui.picker.launchPicker
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.io.File

private const val MAX_STAGED_LIBRARY_PICK = 10
private const val PLACE_CAMERA_FILE_PREFIX = "place"
private const val DEFAULT_PLACE_CAMERA_OWNER_KEY = "place-camera-staging"

@Composable
fun AddHikePlaceRoute(
    hikeId: HikeId,
    initialLatitude: Double,
    initialLongitude: Double,
    onAdded: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    isBackRequested: Boolean = false,
    onBackRequestTaken: () -> Unit = {},
    viewModel: AddHikePlaceViewModel = hiltViewModel<AddHikePlaceViewModel, AddHikePlaceViewModel.Factory>(
        key = "${hikeId.value}:$initialLatitude:$initialLongitude"
    ) { factory ->
        factory.create(hikeId.value, initialLatitude, initialLongitude)
    }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coordinate = viewModel.coordinate.collectAsStateWithLifecycle()
    val form = viewModel.uiState.collectAsCurrentValue()
    val resources = LocalResources.current
    val photoLaunchers = rememberPlacePhotoStagingLaunchers(
        ownerKey = "${hikeId.value}:$initialLatitude:$initialLongitude",
        tempStore = viewModel.cameraCaptureTempStore,
        onSetBusy = viewModel::onSetStagingPhoto,
        onStageCameraPhoto = viewModel::onStageCameraPhoto,
        onCameraCaptureFailed = viewModel::onStageCameraCaptureFailed,
        onStageLibraryPhotos = viewModel::onStageLibraryPhotos,
        onLibraryPickerUnavailable = viewModel::onLibraryPickerUnavailable
    )

    LaunchedEffect(uiState.addedPlaceId) {
        val createdId = uiState.addedPlaceId ?: return@LaunchedEffect
        viewModel.consumeAddedNavigation()
        onAdded(createdId)
    }

    // The photos of a place being added are attached one by one, and a camera photo may exist
    // nowhere else: leaving before the last one would lose it.
    HoldBackWhileBusy(
        isBusy = uiState.isSaving || uiState.addedPlaceId != null,
        hasQuestion = uiState.showSaveRefusal || uiState.photoAttachFailureCount > 0,
        isBackRequested = isBackRequested,
        onBack = onCancel,
        onBackRequestTaken = onBackRequestTaken
    )

    val kindLabel = uiState.symbol?.let { stringResource(it.labelRes()) }.orEmpty()
    // The field asks between compositions too, when the kind may already be another than [kindLabel]'s.
    val currentKindLabel = { form().symbol?.let { resources.getString(it.labelRes()) }.orEmpty() }
    AddHikePlaceScreen(
        uiState = remember(uiState, kindLabel) { uiState.withKindName(kindLabel) },
        coordinateProvider = { coordinate.value },
        nameProvider = { form().withKindName(currentKindLabel()).name },
        noteProvider = { form().note },
        onNameChange = { viewModel.onNameChange(it, currentKindLabel()) },
        onSymbolChange = viewModel::onSymbolChange,
        onNoteChange = viewModel::onNoteChange,
        onAdd = viewModel::onConfirmAdd,
        onCancel = onCancel,
        onDismissSaveRefusal = viewModel::onDismissSaveRefusal,
        onRetryFailedPhotos = viewModel::onConfirmAdd,
        onContinueWithoutFailedPhotos = viewModel::onContinueWithoutFailedPhotos,
        onDismissPhotoAttachError = viewModel::onDismissPhotoAttachError,
        onTakePhoto = photoLaunchers.onTakePhoto,
        onAddPhotos = photoLaunchers.onAddPhotos,
        onRemoveStagedPhoto = viewModel::onRemoveStagedPhoto,
        modifier = modifier
    )
}

private data class PlacePhotoStagingLaunchers(val onTakePhoto: () -> Unit, val onAddPhotos: () -> Unit)

@Suppress("LongParameterList")
@Composable
private fun rememberPlacePhotoStagingLaunchers(
    ownerKey: String,
    tempStore: CameraCaptureTempStore?,
    onSetBusy: (Boolean) -> Unit,
    onStageCameraPhoto: (ByteArray, Long?) -> Unit,
    onCameraCaptureFailed: () -> Unit,
    onStageLibraryPhotos: (List<String>) -> Unit,
    onLibraryPickerUnavailable: () -> Unit
): PlacePhotoStagingLaunchers {
    val onTakePhoto = rememberPlaceCameraStagingAction(
        onSetBusy = onSetBusy,
        onStageCameraPhoto = onStageCameraPhoto,
        onCameraCaptureFailed = onCameraCaptureFailed,
        ownerKey = ownerKey,
        tempStore = tempStore
    )
    val onAddPhotos = rememberPlaceLibraryStagingAction(
        onSetBusy = onSetBusy,
        onStageLibraryPhotos = onStageLibraryPhotos,
        onPickerUnavailable = onLibraryPickerUnavailable
    )
    return PlacePhotoStagingLaunchers(onTakePhoto = onTakePhoto, onAddPhotos = onAddPhotos)
}

@Suppress("LongParameterList")
@Composable
internal fun rememberPlaceCameraStagingAction(
    onSetBusy: (Boolean) -> Unit,
    onStageCameraPhoto: (ByteArray, Long?) -> Unit,
    onCameraCaptureFailed: () -> Unit = {},
    ownerKey: String = DEFAULT_PLACE_CAMERA_OWNER_KEY,
    tempStore: CameraCaptureTempStore? = null,
    fileReader: (suspend (File) -> ByteArray?)? = null,
    clockMillisProvider: () -> Long = { System.currentTimeMillis() },
    uriProvider: (android.content.Context, File) -> android.net.Uri = { ctx, file ->
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
    }
): () -> Unit {
    val launchCapture = rememberCameraCaptureLauncher(
        ownerKey = ownerKey,
        filePrefix = PLACE_CAMERA_FILE_PREFIX,
        busyWhileCameraOpen = true,
        onBusyChanged = onSetBusy,
        onCaptured = { accepted, bytes ->
            onStageCameraPhoto(bytes, accepted.capturedAtEpochMillis)
        },
        onFailed = onCameraCaptureFailed,
        tempStore = tempStore,
        fileReader = fileReader,
        clockMillisProvider = clockMillisProvider,
        uriProvider = uriProvider
    )
    return {
        launchCapture(CameraCaptureTarget(hikeId = ownerKey, placeId = null))
    }
}

@Composable
private fun rememberPlaceLibraryStagingAction(
    onSetBusy: (Boolean) -> Unit,
    onStageLibraryPhotos: (List<String>) -> Unit,
    onPickerUnavailable: () -> Unit
): () -> Unit {
    val libraryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_STAGED_LIBRARY_PICK)
    ) { uris ->
        onStageLibraryPhotos(uris.map { it.toString() })
    }

    return {
        onSetBusy(true)
        libraryLauncher.launchPicker(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            onPickerUnavailable
        )
    }
}

@Suppress("LongParameterList")
@Composable
fun AddHikePlaceScreen(
    uiState: AddHikePlaceUiState,
    coordinateProvider: () -> GeoCoordinate,
    onNameChange: (String) -> Unit,
    onSymbolChange: (TrailPlaceSymbol?) -> Unit,
    onNoteChange: (String) -> Unit,
    onAdd: () -> Unit,
    onCancel: () -> Unit,
    onDismissSaveRefusal: () -> Unit,
    modifier: Modifier = Modifier,
    nameProvider: () -> String = { uiState.name },
    noteProvider: () -> String = { uiState.note },
    onRetryFailedPhotos: () -> Unit = {},
    onContinueWithoutFailedPhotos: () -> Unit = {},
    onDismissPhotoAttachError: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onAddPhotos: () -> Unit = {},
    onRemoveStagedPhoto: (String) -> Unit = {}
) {
    val resources = LocalResources.current
    val unnamedFallback = stringResource(app.openhikes.core.ui.R.string.place_unnamed_fallback)
    val headerTitle = uiState.displayName(unnamedFallback) { resources.getString(it.labelRes()) }
    val namePlaceholder = uiState.symbol?.let { stringResource(it.labelRes()) } ?: unnamedFallback

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.HIKE_PLACE_ADDER)
    ) {
        AddPlaceTopBar(
            canAdd = uiState.canConfirmAdd,
            isSaving = uiState.isSaving,
            onCancel = onCancel,
            onAdd = onAdd
        )
        AddPlaceFormContent(
            uiState = uiState,
            nameProvider = nameProvider,
            noteProvider = noteProvider,
            coordinateProvider = coordinateProvider,
            headerTitle = headerTitle,
            namePlaceholder = namePlaceholder,
            onNameChange = onNameChange,
            onSymbolChange = onSymbolChange,
            onNoteChange = onNoteChange,
            onTakePhoto = onTakePhoto,
            onAddPhotos = onAddPhotos,
            onRemoveStagedPhoto = onRemoveStagedPhoto,
            modifier = Modifier.weight(1f)
        )
    }

    if (uiState.showSaveRefusal) {
        PlaceSaveRefusalDialog(onDismiss = onDismissSaveRefusal)
    }
    if (uiState.photoAttachFailureCount > 0) {
        PlacePhotoAttachFailureDialog(
            failedCount = uiState.photoAttachFailureCount,
            onRetry = onRetryFailedPhotos,
            onContinueWithout = onContinueWithoutFailedPhotos,
            onDismiss = onDismissPhotoAttachError
        )
    }
}

@Composable
private fun PlacePhotoAttachFailureDialog(
    failedCount: Int,
    onRetry: () -> Unit,
    onContinueWithout: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.places_photo_attach_failed_title)) },
        text = {
            Text(
                text = pluralStringResource(
                    R.plurals.places_photo_attach_failed_message,
                    failedCount,
                    failedCount
                )
            )
        },
        confirmButton = {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.defaultMinSize(minHeight = PlaceRowMinHeight)
            ) {
                Text(text = stringResource(R.string.places_action_try_again))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onContinueWithout,
                modifier = Modifier.defaultMinSize(minHeight = PlaceRowMinHeight)
            ) {
                Text(text = stringResource(R.string.places_photo_attach_continue_without))
            }
        }
    )
}

@Suppress("LongParameterList")
@Composable
private fun AddPlaceFormContent(
    uiState: AddHikePlaceUiState,
    nameProvider: () -> String,
    noteProvider: () -> String,
    coordinateProvider: () -> GeoCoordinate,
    headerTitle: String,
    namePlaceholder: String,
    onNameChange: (String) -> Unit,
    onSymbolChange: (TrailPlaceSymbol?) -> Unit,
    onNoteChange: (String) -> Unit,
    onTakePhoto: () -> Unit,
    onAddPhotos: () -> Unit,
    onRemoveStagedPhoto: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(PlaceSectionSpacing),
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(PlaceScreenPadding)
    ) {
        PlaceHeaderRow(
            symbol = uiState.symbol,
            title = headerTitle,
            subtitle = stringResource(R.string.places_provenance_own),
            titleTestTag = OpenHikesTestTags.HIKE_PLACE_ADDER_TITLE
        )
        Text(
            text = stringResource(R.string.places_adder_placement_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(OpenHikesTestTags.HIKE_PLACE_ADDER_HINT)
        )
        AddPlaceDetailsCard(
            symbol = uiState.symbol,
            nameProvider = nameProvider,
            noteProvider = noteProvider,
            namePlaceholder = namePlaceholder,
            onNameChange = onNameChange,
            onSymbolChange = onSymbolChange,
            onNoteChange = onNoteChange
        )
        StagedPlacePhotosSection(
            stagedPhotos = uiState.stagedPhotos,
            isBusy = uiState.isSaving || uiState.isStagingPhoto,
            canRemove = !uiState.isSaving,
            onTakePhoto = onTakePhoto,
            onAddPhotos = onAddPhotos,
            onRemoveStagedPhoto = onRemoveStagedPhoto
        )
        AddPlaceLocationSection(coordinateProvider = coordinateProvider)
    }
}

/** Reads the coordinate itself, so a pan runs this section every frame and not the form around it. */
@Composable
private fun AddPlaceLocationSection(coordinateProvider: () -> GeoCoordinate) {
    TrailPlaceFactsAndLocationSection(
        facts = emptyList(),
        coordinate = coordinateProvider(),
        distanceUnit = DistanceUnit.METRIC,
        openStreetMapUrl = null,
        wikidataPlace = null,
        onOpenUrl = {}
    )
}

/**
 * Leaving this form discards the new place, so its arrow is announced as *Cancel* and is disabled
 * while a save is under way.
 */
@Composable
private fun AddPlaceTopBar(canAdd: Boolean, isSaving: Boolean, onCancel: () -> Unit, onAdd: () -> Unit) {
    SheetHeader(
        title = stringResource(R.string.places_screen_title_new_place),
        navigation = SheetHeaderNavigation.BACK,
        onNavigate = onCancel,
        navigationTestTag = OpenHikesTestTags.HIKE_PLACE_ADDER_CANCEL,
        navigationEnabled = !isSaving,
        navigationDescription = stringResource(R.string.places_action_cancel)
    ) {
        Button(
            onClick = onAdd,
            enabled = canAdd,
            modifier = Modifier
                .padding(end = SheetHeaderFilledActionEndPadding)
                .testTag(OpenHikesTestTags.HIKE_PLACE_ADDER_ADD)
        ) {
            Text(text = stringResource(R.string.places_action_add))
        }
    }
}

@Composable
private fun AddPlaceDetailsCard(
    symbol: TrailPlaceSymbol?,
    nameProvider: () -> String,
    noteProvider: () -> String,
    namePlaceholder: String,
    onNameChange: (String) -> Unit,
    onSymbolChange: (TrailPlaceSymbol?) -> Unit,
    onNoteChange: (String) -> Unit
) {
    val typedName = rememberTypedText(ownerText = nameProvider, onTextChange = onNameChange)
    val typedNote = rememberTypedText(ownerText = noteProvider, onTextChange = onNoteChange)
    PlaceSectionCard(title = stringResource(R.string.places_section_details)) {
        OutlinedTextField(
            state = typedName.state,
            inputTransformation = typedName.report,
            label = { Text(text = stringResource(R.string.places_field_name)) },
            placeholder = { Text(text = namePlaceholder) },
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NAME)
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TrailPlaceKindPickerRow(selected = symbol, onSelect = onSymbolChange)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        OutlinedTextField(
            state = typedNote.state,
            inputTransformation = typedNote.report,
            label = { Text(text = stringResource(R.string.places_field_note)) },
            placeholder = { Text(text = stringResource(R.string.places_field_note_placeholder)) },
            lineLimits = PlaceNoteLineLimits,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag(OpenHikesTestTags.HIKE_PLACE_ADDER_NOTE)
        )
    }
}
