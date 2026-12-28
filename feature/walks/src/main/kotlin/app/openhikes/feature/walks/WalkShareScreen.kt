package app.openhikes.feature.walks

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.ui.components.LibraryUnavailableBody
import app.openhikes.core.ui.haptics.withChoiceHaptics
import app.openhikes.core.ui.picker.launchPicker
import app.openhikes.core.ui.share.PhotoShareSheet
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.ZoneId

private val ShareTouchTargetMin = 48.dp
private const val FORMAT_TRACK_OPACITY = 0.4f

/**
 * Stateful full-window route hosting the walk share card editor.
 */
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
    },
    openShareSheet: (Context, PreparedSharePhoto, String) -> Boolean = { context, prepared, chooserTitle ->
        PhotoShareSheet.open(
            context = context,
            file = prepared.file,
            displayName = prepared.displayName,
            mimeType = prepared.mimeType,
            chooserTitle = chooserTitle
        )
    }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val libraryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.onAction(WalkShareAction.SelectLibraryPhoto(uri.toString()))
        }
    }

    val shareChooserTitle = stringResource(R.string.walk_share_chooser_title)
    LaunchedEffect(uiState.pendingSharePhoto) {
        if (uiState.pendingSharePhoto == null) return@LaunchedEffect
        val prepared = viewModel.claimSharePhoto() ?: return@LaunchedEffect
        if (!openShareSheet(context, prepared, shareChooserTitle)) {
            viewModel.onAction(WalkShareAction.ShareSheetFailed)
        }
    }

    WalkShareScreen(
        uiState = uiState,
        loadThumbnailBytes = viewModel::loadThumbnailBytes,
        onPickFromLibrary = {
            libraryPicker.launchPicker(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) {
                viewModel.onAction(WalkShareAction.PhotoPickFailed)
            }
        },
        onAction = viewModel::onAction,
        onClose = onClose,
        modifier = modifier
    )
}

/**
 * The share card being arranged: the card on black in the shape it will be sent in, the pictures it
 * can be drawn on in a strip beside it, and its shape and the share button in the bar above.
 *
 * There is no settings screen: what a box can change is on a small bar that appears beside that box
 * when it is tapped.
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
    val title = stringResource(R.string.walk_share_editor_title)
    Surface(
        color = Color.Black,
        contentColor = Color.White,
        modifier = modifier
            .fillMaxSize()
            .semantics { paneTitle = title }
            .testTag(OpenHikesTestTags.WALK_SHARE_EDITOR_SCREEN)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val isWide = maxWidth > maxHeight
            val stripState = WalkSharePictureStripState.of(uiState)
            Column(modifier = Modifier.fillMaxSize()) {
                WalkShareTopBar(
                    uiState = uiState,
                    onAction = onAction,
                    onClose = onClose
                )
                if (uiState.isLibraryUnavailable) {
                    LibraryUnavailableBody(modifier = Modifier.weight(1f), contentPadding = PaddingValues(24.dp))
                } else if (uiState.isMissingWalk) {
                    MissingWalkMessage()
                } else if (isWide) {
                    Row(modifier = Modifier.weight(1f)) {
                        WalkShareCardStage(uiState, zoneId, onAction, Modifier.weight(1f))
                        WalkSharePictureStrip(
                            state = stripState,
                            isUpright = true,
                            loadThumbnailBytes = loadThumbnailBytes,
                            onAction = onAction,
                            onPickFromLibrary = onPickFromLibrary
                        )
                    }
                } else {
                    WalkShareCardStage(uiState, zoneId, onAction, Modifier.weight(1f))
                    WalkSharePictureStrip(
                        state = stripState,
                        isUpright = false,
                        loadThumbnailBytes = loadThumbnailBytes,
                        onAction = onAction,
                        onPickFromLibrary = onPickFromLibrary
                    )
                }
            }
        }
    }
    if (uiState.photoLoadFailed) {
        WalkShareMessageDialog(
            messageRes = R.string.walk_share_photo_load_failed,
            onDismiss = { onAction(WalkShareAction.DismissPhotoLoadError) },
            modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_LOAD_ERROR_DIALOG)
        )
    }
    if (uiState.exportFailed) {
        WalkShareMessageDialog(
            messageRes = R.string.walk_share_export_failed,
            onDismiss = { onAction(WalkShareAction.DismissExportError) },
            modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_ERROR_DIALOG)
        )
    }
}

@Composable
private fun MissingWalkMessage() {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.walk_summary_not_found))
    }
}

@Composable
private fun WalkShareTopBar(uiState: WalkShareUiState, onAction: (WalkShareAction) -> Unit, onClose: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp)
    ) {
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .defaultMinSize(minWidth = ShareTouchTargetMin, minHeight = ShareTouchTargetMin)
                .testTag(OpenHikesTestTags.WALK_SHARE_CLOSE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = stringResource(R.string.walk_share_close_description),
                tint = Color.White
            )
        }
        if (uiState.isLibraryUnavailable || uiState.isMissingWalk) return@Row
        Box(contentAlignment = Alignment.Center, modifier = Modifier.weight(1f)) {
            WalkShareFormatPicker(
                format = uiState.layout.format,
                onSelectFormat = withChoiceHaptics(uiState.layout.format) { onAction(WalkShareAction.SetFormat(it)) }
            )
        }
        WalkShareLayoutMenu(uiState = uiState, onAction = onAction)
        if (uiState.isExporting) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(ShareTouchTargetMin)) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            }
        } else {
            IconButton(
                onClick = { onAction(WalkShareAction.ShareCard) },
                enabled = uiState.canShare,
                colors = IconButtonDefaults.iconButtonColors(
                    contentColor = Color.White,
                    disabledContentColor = Color.White.copy(alpha = FORMAT_TRACK_OPACITY)
                ),
                modifier = Modifier
                    .defaultMinSize(minWidth = ShareTouchTargetMin, minHeight = ShareTouchTargetMin)
                    .testTag(OpenHikesTestTags.WALK_SHARE_SEND)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Share),
                    contentDescription = stringResource(R.string.walk_share_send_description)
                )
            }
        }
    }
}

/**
 * Which boxes are on the card, and the way back to where they began. A box with nothing to draw on
 * this card (a trail with no heights has no profile, and a map draws the route) is offered but off.
 */
@Composable
private fun WalkShareLayoutMenu(uiState: WalkShareUiState, onAction: (WalkShareAction) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
            modifier = Modifier
                .defaultMinSize(minWidth = ShareTouchTargetMin, minHeight = ShareTouchTargetMin)
                .testTag(OpenHikesTestTags.WALK_SHARE_LAYOUT)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Dashboard),
                contentDescription = stringResource(R.string.walk_share_layout)
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (widget in WalkShareWidget.menuOrder) {
                val isOn = uiState.isShown(widget)
                WalkShareCheckMenuItem(
                    label = stringResource(WalkShareBoxes.boxNameRes(widget)),
                    icon = WalkShareBoxes.boxIconRes(widget),
                    isOn = isOn,
                    enabled = uiState.isAvailable(widget),
                    onClick = { onAction(WalkShareAction.SetBoxHidden(widget, hidden = isOn)) },
                    modifier = Modifier.testTag(OpenHikesTestTags.walkShareLayoutBox(widget.rawValue))
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.walk_share_reset_layout)) },
                leadingIcon = { Icon(painter = painterResource(OpenHikesIcons.Refresh), contentDescription = null) },
                onClick = {
                    expanded = false
                    onAction(WalkShareAction.ResetLayout)
                },
                modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_RESET)
            )
        }
    }
}

/**
 * The card's shape, as three ratios. TalkBack reads each by its name, which a bare ratio would be
 * read as a time of day.
 */
@Composable
private fun WalkShareFormatPicker(format: WalkShareFormat, onSelectFormat: (WalkShareFormat) -> Unit) {
    val options = WalkShareFormat.pickerOrder
    val track = Color.White.copy(alpha = FORMAT_TRACK_OPACITY)
    SingleChoiceSegmentedButtonRow(modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_FORMAT_PICKER)) {
        options.forEachIndexed { index, option ->
            val name = stringResource(formatName(option))
            SegmentedButton(
                selected = option == format,
                onClick = { onSelectFormat(option) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                icon = {},
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = Color.White,
                    activeContentColor = Color.Black,
                    activeBorderColor = track,
                    inactiveContainerColor = Color.Transparent,
                    inactiveContentColor = Color.White,
                    inactiveBorderColor = track
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = ShareTouchTargetMin)
                    .semantics { contentDescription = name }
                    .testTag(OpenHikesTestTags.walkShareFormat(option.rawValue))
            ) {
                Text(
                    text = option.ratio,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.clearAndSetSemantics {}
                )
            }
        }
    }
}

private fun formatName(format: WalkShareFormat): Int = when (format) {
    WalkShareFormat.STORY -> R.string.walk_share_format_story
    WalkShareFormat.PORTRAIT -> R.string.walk_share_format_portrait
    WalkShareFormat.SQUARE -> R.string.walk_share_format_square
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
