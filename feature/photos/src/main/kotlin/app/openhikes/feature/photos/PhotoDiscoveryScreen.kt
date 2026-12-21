package app.openhikes.feature.photos

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderFilledActionEndPadding
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DiscoveryTouchTarget = 48.dp
private const val MAX_PICKED_PHOTOS = 10

/**
 * Stateful route binding [PhotoDiscoveryViewModel] and the system Photo Picker to
 * [PhotoDiscoveryScreen].
 */
@Composable
fun PhotoDiscoveryRoute(
    hikeId: HikeId,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PhotoDiscoveryViewModel = hiltViewModel<PhotoDiscoveryViewModel, PhotoDiscoveryViewModel.Factory>(
        key = "photo-discovery-${hikeId.value}"
    ) { factory -> factory.create(hikeId.value) }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKED_PHOTOS)
    ) { uris ->
        pickerOpen = false
        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(uris.map { it.toString() }))
    }
    LaunchedEffect(uiState.shouldClose) {
        if (uiState.shouldClose) onDone()
    }

    PhotoDiscoveryScreen(
        uiState = uiState,
        loadThumbnailBytes = viewModel::loadDiscoveryThumbnail,
        onAction = viewModel::onAction,
        onDone = onDone,
        onChoosePhotos = {
            if (!pickerOpen) {
                pickerOpen = true
                try {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (_: ActivityNotFoundException) {
                    pickerOpen = false
                    viewModel.onAction(PhotoDiscoveryAction.PickerUnavailable)
                }
            }
        },
        modifier = modifier
    )
}

/**
 * Stateless *Photos of This Hike* discovery review screen used by the app and screenshot tests.
 */
@Composable
fun PhotoDiscoveryScreen(
    uiState: PhotoDiscoveryUiState,
    loadThumbnailBytes: suspend (String) -> ByteArray?,
    onAction: (PhotoDiscoveryAction) -> Unit,
    onDone: () -> Unit,
    onChoosePhotos: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.PHOTO_DISCOVERY_SCREEN)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            PhotoDiscoveryTopBar(
                phase = uiState.phase,
                onDone = onDone,
                onAddSelected = { onAction(PhotoDiscoveryAction.AddSelected) }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                PhotoDiscoveryPhaseContent(
                    phase = uiState.phase,
                    loadThumbnailBytes = loadThumbnailBytes,
                    onAction = onAction,
                    onChoosePhotos = onChoosePhotos
                )
            }
            val results = uiState.phase as? PhotoDiscoveryPhase.Results
            if (results != null) {
                PhotoDiscoveryBottomBar(
                    results = results,
                    onToggleSelectAll = { onAction(PhotoDiscoveryAction.ToggleSelectAll) },
                    modifier = Modifier.navigationBarsPadding()
                )
            }
        }
    }
}

/**
 * Picking photos to add is a step with its own outcome, so the screen leaves by a Back arrow at the
 * leading edge, well away from *Add* at the trailing edge, as on the new-place form.
 */
@Composable
private fun PhotoDiscoveryTopBar(phase: PhotoDiscoveryPhase, onDone: () -> Unit, onAddSelected: () -> Unit) {
    val results = phase as? PhotoDiscoveryPhase.Results
    SheetHeader(
        title = stringResource(R.string.photo_discovery_title),
        navigation = SheetHeaderNavigation.BACK,
        onNavigate = onDone,
        navigationTestTag = OpenHikesTestTags.PHOTO_DISCOVERY_DONE_BUTTON
    ) {
        if (results != null && results.matches.isNotEmpty()) {
            val count = results.selectedCount
            val label = if (count > 0) {
                stringResource(R.string.photo_discovery_add_label_compact, count)
            } else {
                stringResource(R.string.photo_discovery_add)
            }
            val spoken = if (count > 0) {
                stringResource(R.string.photo_discovery_add_count, count)
            } else {
                stringResource(R.string.photo_discovery_add)
            }
            FilledTonalButton(
                onClick = onAddSelected,
                enabled = count > 0,
                modifier = Modifier
                    .padding(end = SheetHeaderFilledActionEndPadding)
                    .defaultMinSize(minHeight = DiscoveryTouchTarget)
                    .semantics { contentDescription = spoken }
                    .testTag(OpenHikesTestTags.PHOTO_DISCOVERY_ADD_BUTTON)
            ) {
                Text(text = label)
            }
        }
    }
}
