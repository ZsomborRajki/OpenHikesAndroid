package app.openhikes.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikePhotoStore
import app.openhikes.core.data.PhotoBitmapDecoder
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.ui.link.rememberLinkOpener
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.photo.FullScreenPhotoViewer
import app.openhikes.core.ui.photo.PhotoCaption
import app.openhikes.core.ui.photo.PhotoPageNotice
import app.openhikes.core.ui.photo.PhotoPageScope
import app.openhikes.core.ui.photo.PhotoViewerActionButton
import app.openhikes.core.ui.photo.ZoomablePhoto
import app.openhikes.core.ui.photo.rememberPhotoCaptionWords
import app.openhikes.core.ui.photo.rememberPhotoPagerState
import app.openhikes.core.ui.testing.OpenHikesTestTags
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn

private val BrokenPhotoIconSize = 48.dp
private const val MUTED_TEXT_ALPHA = 0.8f
private const val MUTED_ICON_ALPHA = 0.6f

/**
 * Immutable UI state for [CommunityPhotoViewerScreen].
 */
data class CommunityPhotoViewerUiState(
    val photos: List<CommonsTrailPhoto> = emptyList(),
    val currentIndex: Int = 0,
    /** Show on Map framed the photo: the viewer closes onto the screen beneath with its pin open. */
    val closesOntoMap: Boolean = false
) {
    val currentPhoto: CommonsTrailPhoto?
        get() = photos.getOrNull(currentIndex)
}

/**
 * Scoped ViewModel for [CommunityPhotoViewerRoute].
 *
 * The viewer covers the map, so it puts no pins there. It holds the deepest map claim only so
 * Show on Map can frame the photo's spot, then closes onto the screen beneath: a curated trail's
 * preview, whose pin of that photo it opens, or the Commons photo card an area photo was opened
 * from, which the route turns to that photo (see [CommunityPhotoViewerRoute]).
 */
@HiltViewModel(assistedFactory = CommunityPhotoViewerViewModel.Factory::class)
class CommunityPhotoViewerViewModel @AssistedInject constructor(
    @Assisted("ownerKey") private val ownerKey: String,
    @Assisted("startPhotoId") startPhotoId: String,
    private val sessionStore: CommunitySessionStore,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    photoShareRepository: PhotoShareRepository
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("ownerKey") ownerKey: String,
            @Assisted("startPhotoId") startPhotoId: String
        ): CommunityPhotoViewerViewModel
    }

    private val routeKey = CommunityPhotoViewerRoute(ownerKey = ownerKey, startPhotoId = startPhotoId)
    private val previewRouteKey: CommunityTrailPreviewRoute? =
        ownerKey.takeUnless { it == CommunitySessionStore.AREA_OWNER_KEY }?.let(::CommunityTrailPreviewRoute)
    private val selectedPhotoIdState = MutableStateFlow(startPhotoId)
    private val closesOntoMapState = MutableStateFlow(false)
    private val sharer = CommunityPhotoSharer(viewModelScope, sessionStore, photoShareRepository)

    /** The visible photo's Share, kept apart from the gallery's state so paging never restarts it. */
    val shareState: StateFlow<CommunityPhotoShareState> = sharer.state

    private val photosFlow = combine(
        sessionStore.snapshot,
        sessionStore.previewPhotosByOwner
    ) { snapshot, byOwner ->
        if (ownerKey == CommunitySessionStore.AREA_OWNER_KEY) {
            snapshot.areaPhotos
        } else {
            byOwner[ownerKey].orEmpty()
        }
    }.distinctUntilChanged()

    val uiState: StateFlow<CommunityPhotoViewerUiState> = combine(
        photosFlow,
        selectedPhotoIdState,
        closesOntoMapState
    ) { photos, selectedId, closesOntoMap ->
        val index = photos.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
        CommunityPhotoViewerUiState(photos = photos, currentIndex = index, closesOntoMap = closesOntoMap)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = initialUiState(startPhotoId)
    )

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                selectedHikeId = null
            )
        )
    }

    /** The hiker turned to [photoId], unless the gallery has lost it since the viewer drew it. */
    fun onSelectPhoto(photoId: String) {
        if (currentPhotos().any { it.id == photoId }) selectedPhotoIdState.value = photoId
    }

    /**
     * Frames the visible photo's spot and opens its pin on the trail preview beneath, then asks the
     * route to close the viewer onto it.
     */
    fun onShowOnMap() {
        val photo = currentPhoto() ?: return
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = TrailPhotosOverlayState.photoSpotBounds(photo.coordinate)
            )
        )
        mapClaimCoordinator.handCameraBeneath(routeKey)
        previewRouteKey?.let { preview -> trailPhotosOverlayState.openPhotoPin(preview, photo.id, pin = null) }
        closesOntoMapState.value = true
    }

    fun onConsumeCloseOntoMap() {
        closesOntoMapState.value = false
    }

    fun onShare(photo: CommonsTrailPhoto) = sharer.share(photo)

    fun onShareSheetResult(opened: Boolean) = sharer.onShareSheetResult(opened)

    fun onDismissShareFailure() = sharer.dismissFailure()

    override fun onCleared() {
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    private fun currentPhotos(): List<CommonsTrailPhoto> = sessionStore.photosForOwner(ownerKey)

    private fun currentPhoto(): CommonsTrailPhoto? {
        val photos = currentPhotos()
        return photos.firstOrNull { it.id == selectedPhotoIdState.value } ?: photos.firstOrNull()
    }

    private fun initialUiState(startPhotoId: String): CommunityPhotoViewerUiState {
        val photos = sessionStore.photosForOwner(ownerKey)
        val index = photos.indexOfFirst { it.id == startPhotoId }.takeIf { it >= 0 } ?: 0
        return CommunityPhotoViewerUiState(photos = photos, currentIndex = index)
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val INITIAL_CLAIM_DEPTH = 3
    }
}

/**
 * Stateful Navigation 3 entry composable for [CommunityPhotoViewerRoute]. [onShowOnMap] closes
 * the viewer onto the screen beneath once Show on Map has framed the photo, named by its ID, there.
 */
@Composable
fun CommunityPhotoViewerRoute(
    ownerKey: String,
    startPhotoId: String,
    onBack: () -> Unit,
    onShowOnMap: (photoId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CommunityPhotoViewerViewModel =
        hiltViewModel<CommunityPhotoViewerViewModel, CommunityPhotoViewerViewModel.Factory>(
            key = "community-photo-viewer-$ownerKey-$startPhotoId"
        ) { factory -> factory.create(ownerKey, startPhotoId) }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()
    val openLink = rememberLinkOpener()

    CommunityPhotoShareEffects(
        state = shareState,
        onShareSheetResult = viewModel::onShareSheetResult,
        onDismissFailure = viewModel::onDismissShareFailure
    )
    LaunchedEffect(uiState.closesOntoMap) {
        if (uiState.closesOntoMap) {
            viewModel.onConsumeCloseOntoMap()
            uiState.currentPhoto?.let { photo -> onShowOnMap(photo.id) }
        }
    }

    CommunityPhotoViewerScreen(
        uiState = uiState,
        onSelectPhoto = viewModel::onSelectPhoto,
        onShowOnMap = viewModel::onShowOnMap,
        onShare = viewModel::onShare,
        onBack = onBack,
        onOpenUrl = openLink,
        modifier = modifier
    )
}

/**
 * Stateless full-screen viewer of Wikimedia Commons photographs, used by the app and screenshot
 * tests. The credit bar names each photo's author, with links to its Commons page and license.
 *
 * Each page reads its picture with [loadPhoto], showing a spinner until it answers and the
 * couldn't-display notice only when it answers with nothing. [decodedPhotos] stands in for pictures
 * already decoded, so previews can show a loaded photo, and [barsInitiallyVisible] `false` shows it
 * with the bars cleared away, as a tap leaves it.
 */
@Composable
fun CommunityPhotoViewerScreen(
    uiState: CommunityPhotoViewerUiState,
    onSelectPhoto: (photoId: String) -> Unit,
    onShowOnMap: () -> Unit,
    onShare: (CommonsTrailPhoto) -> Unit,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    decodedPhotos: Map<String, ImageBitmap> = emptyMap(),
    barsInitiallyVisible: Boolean = true,
    loadPhoto: suspend (CommonsTrailPhoto) -> ImageBitmap? = { photo ->
        PhotoBitmapDecoder.decodeUprightFile(photo.localFilePath, HikePhotoStore.DISPLAY_MAX_EDGE_PX)?.asImageBitmap()
    }
) {
    val photos = uiState.photos
    val photoIds = remember(photos) { photos.map { it.id } }
    // By ID, never by index: the gallery may already hold a list this screen has not drawn yet.
    val pagerState = rememberPhotoPagerState(pageKeys = photoIds, currentPage = uiState.currentIndex) { page ->
        photoIds.getOrNull(page)?.let(onSelectPhoto)
    }
    val captionWords = rememberPhotoCaptionWords()
    val current = uiState.currentPhoto
    val caption = remember(current, captionWords) {
        current?.let { photo -> PhotoCaption.commons(photo.credit.author, photo.toHikePhotoLicense(), captionWords) }
    }
    val title = if (current != null) {
        stringResource(R.string.community_photo_viewer_title_plain, uiState.currentIndex + 1, photos.size)
    } else {
        stringResource(R.string.commons_photo_title)
    }

    Box(modifier = modifier.testTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER)) {
        FullScreenPhotoViewer(
            pagerState = pagerState,
            title = title,
            onBack = onBack,
            caption = caption,
            onOpenUrl = onOpenUrl,
            pageKey = { index -> photoIds[index] },
            backButtonTag = OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK,
            barsInitiallyVisible = barsInitiallyVisible,
            actions = {
                if (current != null) {
                    PhotoViewerActionButton(
                        iconRes = OpenHikesIcons.Map,
                        contentDescription = stringResource(R.string.community_photo_show_on_map),
                        onClick = onShowOnMap,
                        modifier = Modifier.testTag(OpenHikesTestTags.COMMUNITY_PHOTO_SHOW_ON_MAP)
                    )
                    PhotoViewerActionButton(
                        iconRes = OpenHikesIcons.Share,
                        contentDescription = stringResource(R.string.community_photo_share),
                        onClick = { onShare(current) },
                        modifier = Modifier.testTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON)
                    )
                }
            }
        ) { page ->
            val photo = photos[page]
            CommunityPhotoPage(photo = photo, decoded = decodedPhotos[photo.id], loadPhoto = loadPhoto)
        }
        if (photos.isEmpty()) {
            Text(
                text = stringResource(R.string.community_photo_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = MUTED_TEXT_ALPHA),
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun PhotoPageScope.CommunityPhotoPage(
    photo: CommonsTrailPhoto,
    decoded: ImageBitmap?,
    loadPhoto: suspend (CommonsTrailPhoto) -> ImageBitmap?
) {
    val latestLoadPhoto by rememberUpdatedState(loadPhoto)
    val pageState by produceState(
        initialValue = decoded?.let(CommunityPhotoPageState::Ready) ?: CommunityPhotoPageState.Loading,
        photo.id,
        photo.localFilePath,
        decoded
    ) {
        if (decoded != null) {
            value = CommunityPhotoPageState.Ready(decoded)
            return@produceState
        }
        value = CommunityPhotoPageState.Loading
        value = latestLoadPhoto(photo)?.let(CommunityPhotoPageState::Ready) ?: CommunityPhotoPageState.Unavailable
    }
    when (val current = pageState) {
        CommunityPhotoPageState.Loading -> Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.photoPageActions())
        }
        is CommunityPhotoPageState.Ready -> ZoomablePhoto(
            bitmap = current.bitmap,
            contentDescription = CommunityFormatters.formatCreditLine(LocalContext.current, photo.credit)
        )
        CommunityPhotoPageState.Unavailable -> CommunityPhotoUnavailableNotice()
    }
}

/** A page's picture: still being read, ready, or not there to show. */
private sealed interface CommunityPhotoPageState {
    data object Loading : CommunityPhotoPageState

    data class Ready(val bitmap: ImageBitmap) : CommunityPhotoPageState

    data object Unavailable : CommunityPhotoPageState
}

@Composable
private fun PhotoPageScope.CommunityPhotoUnavailableNotice() {
    PhotoPageNotice {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .semantics(mergeDescendants = true) {}
                .photoPageActions()
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Photo),
                contentDescription = null,
                tint = Color.White.copy(alpha = MUTED_ICON_ALPHA),
                modifier = Modifier.size(BrokenPhotoIconSize)
            )
            Text(
                text = stringResource(R.string.community_photo_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = MUTED_TEXT_ALPHA)
            )
        }
    }
}
