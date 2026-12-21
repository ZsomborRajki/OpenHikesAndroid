package app.openhikes.feature.photos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.PhotoBitmapDecoder
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoUnavailableReason
import app.openhikes.core.ui.components.PhotoPresentationFormatter
import app.openhikes.core.ui.format.rememberIs24HourClock
import app.openhikes.core.ui.photo.FullScreenPhotoViewer
import app.openhikes.core.ui.photo.PhotoCaption
import app.openhikes.core.ui.photo.PhotoPageNotice
import app.openhikes.core.ui.photo.PhotoPageScope
import app.openhikes.core.ui.photo.PhotoViewerActionButton
import app.openhikes.core.ui.photo.ZoomablePhoto
import app.openhikes.core.ui.photo.rememberPhotoCaptionWords
import app.openhikes.core.ui.photo.rememberPhotoPagerState
import app.openhikes.core.ui.share.PhotoShareSheet
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val ViewerTouchTarget = 48.dp
private val ToolbarDestructiveGap = 16.dp
private const val DISPLAY_MAX_EDGE_PX = 2688

/**
 * Stateful route binding [HikePhotoViewerViewModel] to [HikePhotoViewerScreen]. [onShowOnMap]
 * closes the viewer onto the screen beneath once Show on Map has framed the photo there.
 */
@Composable
fun HikePhotoViewerRoute(
    hikeId: HikeId,
    startPhotoId: String,
    onBack: () -> Unit,
    onShowOnMap: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: HikePhotoViewerViewModel = hiltViewModel<HikePhotoViewerViewModel, HikePhotoViewerViewModel.Factory>(
        key = "photo-viewer-${hikeId.value}-$startPhotoId"
    ) { factory -> factory.create(hikeId.value, startPhotoId) }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(uiState.shouldClose) {
        if (uiState.shouldClose) onBack()
    }
    LaunchedEffect(uiState.closesOntoMap) {
        if (uiState.closesOntoMap) {
            viewModel.onAction(HikePhotoViewerAction.ConsumeCloseOntoMap)
            onShowOnMap()
        }
    }
    val shareChooserTitle = stringResource(R.string.photos_share_chooser_title)
    LaunchedEffect(uiState.pendingSharePhoto) {
        val prepared = uiState.pendingSharePhoto ?: return@LaunchedEffect
        val opened = PhotoShareSheet.open(
            context = context,
            file = prepared.file,
            displayName = prepared.displayName,
            mimeType = prepared.mimeType,
            chooserTitle = shareChooserTitle,
            // A Commons copy's credit goes as the message too; the hiker's own photo goes alone.
            text = prepared.creditText
        )
        viewModel.onAction(
            if (opened) HikePhotoViewerAction.ConsumeShareFile else HikePhotoViewerAction.ShareSheetFailed
        )
    }

    HikePhotoViewerScreen(
        uiState = uiState,
        loadPageContent = viewModel::loadPageContent,
        onAction = viewModel::onAction,
        onBack = onBack,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        modifier = modifier
    )
}

/**
 * Stateless full-screen viewer of a hike's photos, used by the app and screenshot tests. The
 * credit bar names a Commons copy's author with links to its page and license, someone else's
 * photo by its author, and the hiker's own by when it was taken in [zoneId].
 *
 * [decodedPhotos] stands in for pictures already decoded, so previews can show a loaded photo, and
 * [barsInitiallyVisible] `false` shows it with the bars cleared away, as a tap leaves it.
 */
@Composable
fun HikePhotoViewerScreen(
    uiState: HikePhotoViewerUiState,
    loadPageContent: suspend (HikePhoto) -> PhotoPageContent,
    onAction: (HikePhotoViewerAction) -> Unit,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    zoneId: ZoneId = ZoneId.systemDefault(),
    is24Hour: Boolean = rememberIs24HourClock(),
    decodedPhotos: Map<String, ImageBitmap> = emptyMap(),
    barsInitiallyVisible: Boolean = true
) {
    val photos = uiState.photos
    val photoIds = remember(photos) { photos.map { it.id } }
    val pagerState = rememberPhotoPagerState(pageKeys = photoIds, currentPage = uiState.currentIndex) { page ->
        photos.getOrNull(page)?.let { onAction(HikePhotoViewerAction.SelectPhoto(it.id)) }
    }
    val captionWords = rememberPhotoCaptionWords()
    val current = uiState.currentPhoto
    val caption = remember(current, uiState.hikeTitle, captionWords, zoneId, is24Hour) {
        current?.let { photo ->
            PhotoCaption.hikePhoto(photo, uiState.hikeTitle, captionWords) { epochMillis ->
                PhotoPresentationFormatter.formatTimestamp(epochMillis, zoneId, is24Hour = is24Hour)
            }
        }
    }
    val title = if (photos.isNotEmpty() && uiState.currentIndex >= 0) {
        stringResource(R.string.photos_viewer_position_title, uiState.currentIndex + 1, photos.size)
    } else {
        stringResource(R.string.photos_viewer_fallback_title)
    }

    FullScreenPhotoViewer(
        pagerState = pagerState,
        title = title,
        onBack = onBack,
        caption = caption,
        onOpenUrl = onOpenUrl,
        pageKey = { index -> photoIds[index] },
        modifier = modifier.testTag(OpenHikesTestTags.PHOTO_VIEWER),
        barsInitiallyVisible = barsInitiallyVisible,
        actions = {
            if (current != null) {
                PhotoViewerActions(
                    currentPhotoId = current.id,
                    isAnchored = current.isAnchored,
                    canShare = uiState.canShareCurrent,
                    isDeleting = uiState.isDeleting,
                    onAction = onAction
                )
            }
        }
    ) { page ->
        val photo = photos[page]
        PhotoViewerPage(
            photo = photo,
            loadPageContent = loadPageContent,
            reloadKey = uiState.pageReloadKeys[photo.id] ?: 0,
            isDownloading = photo.id in uiState.downloadingPhotoIds,
            decoded = decodedPhotos[photo.id],
            onRequestDelete = { onAction(HikePhotoViewerAction.RequestDeletePhoto(photo.id)) },
            onRetryDownload = { onAction(HikePhotoViewerAction.RetryDownload(photo.id)) }
        )
    }

    PhotoViewerDialogs(uiState = uiState, onAction = onAction)
}

@Composable
private fun PhotoViewerActions(
    currentPhotoId: String,
    isAnchored: Boolean,
    canShare: Boolean,
    isDeleting: Boolean,
    onAction: (HikePhotoViewerAction) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (isAnchored) {
            PhotoViewerActionButton(
                iconRes = OpenHikesIcons.Place,
                contentDescription = stringResource(R.string.photos_action_show_on_map),
                onClick = { onAction(HikePhotoViewerAction.ShowOnMap) },
                modifier = Modifier.testTag(OpenHikesTestTags.PHOTO_SHOW_ON_MAP_BUTTON)
            )
        }
        if (canShare) {
            PhotoViewerActionButton(
                iconRes = OpenHikesIcons.Share,
                contentDescription = stringResource(R.string.photos_action_share),
                onClick = { onAction(HikePhotoViewerAction.ShareCurrent) },
                modifier = Modifier.testTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON)
            )
        }
        Spacer(modifier = Modifier.width(ToolbarDestructiveGap))
        PhotoViewerActionButton(
            iconRes = OpenHikesIcons.Delete,
            contentDescription = stringResource(R.string.photos_action_delete),
            onClick = { onAction(HikePhotoViewerAction.RequestDeletePhoto(currentPhotoId)) },
            enabled = !isDeleting,
            tint = ViewerDestructiveContent,
            modifier = Modifier.testTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON)
        )
    }
}

@Suppress("InjectDispatcher", "LongParameterList")
@Composable
private fun PhotoPageScope.PhotoViewerPage(
    photo: HikePhoto,
    loadPageContent: suspend (HikePhoto) -> PhotoPageContent,
    reloadKey: Int,
    isDownloading: Boolean,
    decoded: ImageBitmap?,
    onRequestDelete: () -> Unit,
    onRetryDownload: () -> Unit
) {
    var retryCount by remember(photo.id) { mutableIntStateOf(0) }
    val photographDescription = stringResource(R.string.photos_viewer_photograph_description)
    val pageState by produceState(
        initialValue = decoded?.let(PhotoPageState::BitmapReady) ?: PhotoPageState.Loading,
        photo.id,
        retryCount,
        reloadKey
    ) {
        if (decoded != null) return@produceState
        value = when (val loaded = loadPageContent(photo)) {
            PhotoPageContent.Loading -> PhotoPageState.Loading
            is PhotoPageContent.Unavailable -> PhotoPageState.Unavailable(loaded.reason)
            is PhotoPageContent.Ready -> {
                val bitmap = withContext(Dispatchers.Default) { decodeDisplayBitmap(loaded.bytes) }
                bitmap?.let(PhotoPageState::BitmapReady)
                    ?: PhotoPageState.Unavailable(PhotoUnavailableReason.UNREADABLE)
            }
        }
    }

    when (val current = pageState) {
        PhotoPageState.Loading -> Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.photoPageActions())
        }
        is PhotoPageState.BitmapReady -> ZoomablePhoto(
            bitmap = current.bitmap,
            contentDescription = photographDescription
        )
        is PhotoPageState.Unavailable -> PhotoPageNotice {
            PhotoUnavailableView(
                reason = current.reason,
                // A missing Commons copy is downloaded again; anything else is read from disk again.
                onRetry = if (current.reason == PhotoUnavailableReason.NOT_DOWNLOADED) {
                    onRetryDownload
                } else {
                    { retryCount += 1 }
                },
                onRemove = onRequestDelete,
                isRetrying = isDownloading,
                modifier = Modifier
                    .semantics(mergeDescendants = true) {}
                    .photoPageActions()
            )
        }
    }
}

private sealed interface PhotoPageState {
    data object Loading : PhotoPageState

    data class BitmapReady(val bitmap: ImageBitmap) : PhotoPageState

    data class Unavailable(val reason: PhotoUnavailableReason) : PhotoPageState
}

@Composable
private fun PhotoViewerDialogs(uiState: HikePhotoViewerUiState, onAction: (HikePhotoViewerAction) -> Unit) {
    uiState.pendingDelete?.let { pending ->
        AlertDialog(
            onDismissRequest = { onAction(HikePhotoViewerAction.DismissDelete) },
            modifier = Modifier.testTag(OpenHikesTestTags.PHOTO_DELETE_DIALOG),
            title = { Text(text = stringResource(R.string.photos_delete_dialog_title)) },
            text = { Text(text = stringResource(R.string.photos_delete_dialog_message)) },
            confirmButton = {
                TextButton(
                    onClick = { onAction(HikePhotoViewerAction.ConfirmDeleteTarget(pending)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = ViewerTouchTarget)
                        .testTag(OpenHikesTestTags.PHOTO_DELETE_CONFIRM)
                ) {
                    Text(
                        text = stringResource(R.string.photos_delete_dialog_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onAction(HikePhotoViewerAction.DismissDelete) },
                    modifier = Modifier.defaultMinSize(minHeight = ViewerTouchTarget)
                ) {
                    Text(text = stringResource(R.string.photos_action_cancel))
                }
            }
        )
    }

    uiState.errorMessage?.let { error ->
        val messageRes = when (error) {
            PhotoViewerError.SHARE_FAILED -> R.string.photos_share_failed
            PhotoViewerError.DELETE_FAILED -> R.string.photos_delete_failed
            PhotoViewerError.DOWNLOAD_OFFLINE -> R.string.photos_download_offline
            PhotoViewerError.DOWNLOAD_DATA_SAVER -> R.string.photos_download_data_saver
            PhotoViewerError.DOWNLOAD_FAILED -> R.string.photos_download_failed
        }
        AlertDialog(
            onDismissRequest = { onAction(HikePhotoViewerAction.DismissError) },
            text = { Text(text = stringResource(messageRes)) },
            confirmButton = {
                TextButton(
                    onClick = { onAction(HikePhotoViewerAction.DismissError) },
                    modifier = Modifier.defaultMinSize(minHeight = ViewerTouchTarget)
                ) {
                    Text(text = stringResource(R.string.photos_action_close))
                }
            }
        )
    }
}

private fun decodeDisplayBitmap(bytes: ByteArray): ImageBitmap? =
    PhotoBitmapDecoder.decodeUprightBitmap(bytes, DISPLAY_MAX_EDGE_PX)?.asImageBitmap()
