package app.openhikes.feature.walks

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ShareTouchTargetMin = 48.dp
private val PickerThumbnailMinSize = 104.dp
private val PickerThumbnailCornerRadius = 10.dp
private val EditorTopBarScrim = Color(0x73000000)
private const val WORDMARK_BAND_HALF = WalkShareLayout.WORDMARK_BAND / 2.0

/**
 * Stateful full-window route hosting the Walk Share photo picker and interactive card editor.
 */
@Suppress("InjectDispatcher")
@Composable
fun WalkShareRoute(
    hikeId: HikeId,
    walkId: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WalkShareViewModel = hiltViewModel<WalkShareViewModel, WalkShareViewModel.Factory>(
        key = "walk-share-${hikeId.value}-$walkId"
    ) { factory ->
        factory.create(rawHikeId = hikeId.value, walkId = walkId)
    }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current
    val coroutineScope = rememberCoroutineScope()

    val libraryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes != null && bytes.isNotEmpty()) {
                viewModel.onAction(WalkShareAction.SelectLibraryBytes(bytes))
            } else {
                viewModel.onAction(WalkShareAction.PhotoPickFailed)
            }
        }
    }

    BackHandler(enabled = uiState.stage == WalkShareStage.EDITOR) {
        viewModel.onAction(WalkShareAction.BackToPicker)
    }

    LaunchedEffect(uiState.pendingSharePhoto) {
        val prepared = uiState.pendingSharePhoto ?: return@LaunchedEffect
        sharePreparedCard(context, prepared)
        viewModel.onAction(WalkShareAction.ConsumeSharePhoto)
    }

    LaunchedEffect(uiState.announcementEvent?.token) {
        val event = uiState.announcementEvent ?: return@LaunchedEffect
        val message = WalkShareFormatting.spokenPlacement(
            centerFraction = event.centerFraction,
            scale = event.scale,
            canvas = uiState.canvasSize,
            context = context
        )
        @Suppress("DEPRECATION")
        view.announceForAccessibility(message)
        viewModel.onAction(WalkShareAction.ConsumeAnnouncement(event.token))
    }

    WalkShareScreen(
        uiState = uiState,
        loadThumbnailBytes = viewModel::loadThumbnailBytes,
        onPickFromLibrary = {
            runCatching {
                libraryPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }.onFailure {
                viewModel.onAction(WalkShareAction.PhotoPickFailed)
            }
        },
        onAction = viewModel::onAction,
        onClose = onClose,
        modifier = modifier
    )
}

/**
 * Stateless entry switching between [WalkSharePickerScreen] and [WalkShareEditorScreen].
 */
@Composable
fun WalkShareScreen(
    uiState: WalkShareUiState,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onPickFromLibrary: () -> Unit,
    onAction: (WalkShareAction) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    zoneId: ZoneId = ZoneId.systemDefault()
) {
    when (uiState.stage) {
        WalkShareStage.PICKER -> WalkSharePickerScreen(
            uiState = uiState,
            loadThumbnailBytes = loadThumbnailBytes,
            onPickFromLibrary = onPickFromLibrary,
            onSelectPhoto = { photo -> onAction(WalkShareAction.SelectHikePhoto(photo)) },
            onDismissLoadError = { onAction(WalkShareAction.DismissPhotoLoadError) },
            onClose = onClose,
            modifier = modifier
        )
        WalkShareStage.EDITOR -> WalkShareEditorScreen(
            uiState = uiState,
            onAction = onAction,
            zoneId = zoneId,
            modifier = modifier
        )
    }
}

/**
 * Material 3 Expressive photo chooser offering the device photo library and this hike's eligible
 * photographs (walk photos first, excluding place-only and Wikimedia Commons licensed copies).
 */
@Composable
fun WalkSharePickerScreen(
    uiState: WalkShareUiState,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onPickFromLibrary: () -> Unit,
    onSelectPhoto: (HikePhoto) -> Unit,
    onDismissLoadError: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.WALK_SHARE_PICKER_SCREEN)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                WalkSharePickerTopBar(onClose = onClose)
                WalkSharePickerGrid(
                    uiState = uiState,
                    loadThumbnailBytes = loadThumbnailBytes,
                    onPickFromLibrary = onPickFromLibrary,
                    onSelectPhoto = onSelectPhoto,
                    modifier = Modifier.weight(1f)
                )
            }
            if (!uiState.isRouteReady || uiState.isLoadingPhoto) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.2f))
                ) {
                    CircularProgressIndicator()
                }
            }
        }
    }
    if (uiState.photoLoadFailed) {
        WalkShareMessageDialog(
            messageRes = R.string.walk_share_photo_load_failed,
            onDismiss = onDismissLoadError,
            modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_LOAD_ERROR_DIALOG)
        )
    }
}

@Composable
private fun WalkSharePickerGrid(
    uiState: WalkShareUiState,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onPickFromLibrary: () -> Unit,
    onSelectPhoto: (HikePhoto) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = PickerThumbnailMinSize),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
    ) {
        item(key = "library_button", span = { GridItemSpan(maxLineSpan) }) {
            FilledTonalButton(
                onClick = onPickFromLibrary,
                enabled = uiState.isPickerInteractive,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .testTag(OpenHikesTestTags.WALK_SHARE_LIBRARY)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.PhotoLibrary),
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize)
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(text = stringResource(R.string.walk_share_choose_from_library))
            }
        }
        if (uiState.offeredPhotos.isNotEmpty()) {
            item(key = "hike_photos_header", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = stringResource(R.string.walk_share_hike_photos_heading),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 4.dp)
                        .semantics { heading() }
                )
            }
            itemsIndexed(items = uiState.offeredPhotos, key = { _, photo -> photo.id }) { index, photo ->
                WalkSharePhotoTile(
                    photo = photo,
                    index = index,
                    enabled = uiState.isPickerInteractive,
                    loadThumbnailBytes = loadThumbnailBytes,
                    onClick = { onSelectPhoto(photo) }
                )
            }
        }
    }
}

@Composable
private fun WalkSharePickerTopBar(onClose: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp)
    ) {
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .defaultMinSize(minWidth = ShareTouchTargetMin, minHeight = ShareTouchTargetMin)
                .testTag(OpenHikesTestTags.WALK_SHARE_CLOSE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = stringResource(R.string.walk_share_close_description)
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.walk_share_picker_title),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
    }
}

@Suppress("InjectDispatcher")
@Composable
private fun WalkSharePhotoTile(
    photo: HikePhoto,
    index: Int,
    enabled: Boolean,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onClick: () -> Unit
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photo.id) {
        val bytes = loadThumbnailBytes(photo)
        value = if (bytes != null) {
            withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        } else {
            null
        }
    }
    val label = stringResource(R.string.walk_share_photo_tile_description, index + 1)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(PickerThumbnailCornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .testTag(OpenHikesTestTags.walkSharePhoto(index))
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                painter = painterResource(OpenHikesIcons.Photo),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Full-bleed interactive walk share card editor: drag/pinch the stats and route boxes, pan/zoom
 * the photograph behind them, style the selected box via the floating pill bar, and export a
 * `1080 px`-wide JPEG matching the screen's aspect ratio.
 */
@Composable
fun WalkShareEditorScreen(
    uiState: WalkShareUiState,
    onAction: (WalkShareAction) -> Unit,
    modifier: Modifier = Modifier,
    zoneId: ZoneId = ZoneId.systemDefault()
) {
    val trailTint = parseHexColorOrDefault(uiState.tintHex, MaterialTheme.colorScheme.primary).toOpaque()

    Surface(
        color = Color.Black,
        contentColor = Color.White,
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.WALK_SHARE_EDITOR_SCREEN)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val canvasSize = WalkShareSize(width = maxWidth.value.toDouble(), height = maxHeight.value.toDouble())
            val hasCanvas = canvasSize.width > 0.0 && canvasSize.height > 0.0
            LaunchedEffect(canvasSize) {
                if (hasCanvas) onAction(WalkShareAction.SetCanvasSize(canvasSize))
            }

            WalkShareEditorCanvasBody(
                uiState = uiState,
                trailTint = trailTint,
                canvasSize = canvasSize,
                hasCanvas = hasCanvas,
                zoneId = zoneId,
                onAction = onAction
            )
            WalkShareEditorTopBar(
                canShare = uiState.canShare,
                isExporting = uiState.isExporting,
                onBack = { onAction(WalkShareAction.BackToPicker) },
                onShare = { onAction(WalkShareAction.ShareCard) },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
            )
            WalkShareBoxControls(
                selectedWidget = uiState.selectedWidget,
                layout = uiState.layout,
                canvasHeightDp = canvasSize.height,
                onAction = onAction,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    if (uiState.exportFailed) {
        WalkShareMessageDialog(
            messageRes = R.string.walk_share_export_failed,
            onDismiss = { onAction(WalkShareAction.DismissExportError) }
        )
    }
}

@Composable
private fun WalkShareEditorCanvasBody(
    uiState: WalkShareUiState,
    trailTint: Color,
    canvasSize: WalkShareSize,
    hasCanvas: Boolean,
    zoneId: ZoneId,
    onAction: (WalkShareAction) -> Unit
) {
    val photo = uiState.editorPhoto
    val figures = uiState.figures
    if (photo == null || figures == null || !hasCanvas) return

    Box(modifier = Modifier.fillMaxSize()) {
        WalkShareEditablePhoto(photo, uiState.editorPhotoSize, uiState.photoFrame, canvasSize, onAction)
        WalkShareEditableBox(
            widget = WalkShareWidget.ROUTE,
            figures = figures,
            shape = uiState.shape,
            trailTint = trailTint,
            layout = uiState.layout,
            distanceUnit = uiState.distanceUnit,
            isSelected = uiState.selectedWidget == WalkShareWidget.ROUTE,
            canvasSize = canvasSize,
            zoneId = zoneId,
            onAction = onAction
        )
        WalkShareEditableBox(
            widget = WalkShareWidget.STATS,
            figures = figures,
            shape = uiState.shape,
            trailTint = trailTint,
            layout = uiState.layout,
            distanceUnit = uiState.distanceUnit,
            isSelected = uiState.selectedWidget == WalkShareWidget.STATS,
            canvasSize = canvasSize,
            zoneId = zoneId,
            onAction = onAction
        )
        WalkShareWordmark(
            unitDp = WalkShareLayout.unit(canvasSize).toFloat(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = -(canvasSize.height * WORDMARK_BAND_HALF).dp)
        )
    }
}

@Composable
private fun WalkShareMessageDialog(
    @androidx.annotation.StringRes messageRes: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        text = { Text(text = stringResource(messageRes)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = ShareTouchTargetMin)
            ) {
                Text(text = stringResource(R.string.walk_share_ok))
            }
        }
    )
}

@Composable
private fun WalkShareEditorTopBar(
    canShare: Boolean,
    isExporting: Boolean,
    onBack: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(EditorTopBarScrim)
            .padding(horizontal = 4.dp, vertical = 4.dp)
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .defaultMinSize(minWidth = ShareTouchTargetMin, minHeight = ShareTouchTargetMin)
                .testTag(OpenHikesTestTags.WALK_SHARE_EDITOR_BACK)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ArrowBack),
                contentDescription = stringResource(R.string.walk_share_editor_back_description),
                tint = Color.White
            )
        }
        Text(
            text = stringResource(R.string.walk_share_editor_title),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
        if (isExporting) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(ShareTouchTargetMin)
            ) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp)
                )
            }
        } else {
            IconButton(
                onClick = onShare,
                enabled = canShare,
                modifier = Modifier
                    .defaultMinSize(minWidth = ShareTouchTargetMin, minHeight = ShareTouchTargetMin)
                    .testTag(OpenHikesTestTags.WALK_SHARE_SEND)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Share),
                    contentDescription = stringResource(R.string.walk_share_send_description),
                    tint = if (canShare) Color.White else Color.White.copy(alpha = 0.4f)
                )
            }
        }
    }
}

private fun sharePreparedCard(context: Context, prepared: PreparedSharePhoto) {
    runCatching {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, prepared.file, prepared.displayName)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, context.getString(R.string.walk_share_chooser_title))
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }
}
