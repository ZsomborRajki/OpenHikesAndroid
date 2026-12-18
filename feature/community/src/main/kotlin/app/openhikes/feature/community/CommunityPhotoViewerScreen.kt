package app.openhikes.feature.community

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.CommunityBlockListRepository
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.TrailPhotosClaim
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityCloudConfig
import app.openhikes.core.model.CommunityReport
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoCreditPlacement
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.PublishedHikeTestTags
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val ViewerTouchTarget = 48.dp
private val BesideCreditMaxWidth = 140.dp
private val BrokenPhotoIconSize = 48.dp
private const val DISPLAY_MAX_EDGE_PX = 2688
private const val TOP_BAR_SCRIM_ALPHA = 0.55f
private const val CONTROL_SCRIM_ALPHA = 0.72f
private const val DISABLED_ICON_ALPHA = 0.35f

/**
 * Immutable UI state for [CommunityPhotoViewerScreen].
 */
data class CommunityPhotoViewerUiState(
    val photos: List<CommonsTrailPhoto> = emptyList(),
    val currentIndex: Int = 0,
    val isMapRevealed: Boolean = false,
    val pendingRevealMapToken: Long = 0L,
    val pendingExpandFullHeightToken: Long = 0L,
    val isClosing: Boolean = false
) {
    val currentPhoto: CommonsTrailPhoto?
        get() = photos.getOrNull(currentIndex)

    val canStepPrevious: Boolean
        get() = currentIndex > 0

    val canStepNext: Boolean
        get() = currentIndex in 0 until (photos.size - 1)
}

/**
 * Scoped ViewModel for [CommunityPhotoViewerRoute].
 *
 * A curated trail's gallery shows its photos' pins on the map while it claims it: the preview
 * route publishes them under its own key, and the shell draws pins only for the deepest claim, so
 * the viewer mirrors them under its own key (late arrivals included) with handlers of its own.
 * While the map is revealed the pin of the visible page stays selected and the camera follows
 * paging without changing the hiker's zoom; tapping the pin's picture brings back this gallery at
 * that photo. Leaving the gallery withdraws the mirrored pins, so no callout outlives it.
 *
 * Area photos ([CommunitySessionStore.AREA_OWNER_KEY]) already stand on the map as Community area
 * pins under every Community route, so they are not mirrored.
 *
 * A photo another hiker added to the trail can be reported or its sharer blocked from here, as on
 * iOS; a photo that came with a published hike is reported with the hike, from its preview.
 */
@Suppress("TooManyFunctions")
@HiltViewModel(assistedFactory = CommunityPhotoViewerViewModel.Factory::class)
class CommunityPhotoViewerViewModel @AssistedInject constructor(
    @Assisted("ownerKey") private val ownerKey: String,
    @Assisted("startPhotoId") startPhotoId: String,
    private val sessionStore: CommunitySessionStore,
    private val mapClaimCoordinator: MapClaimCoordinator,
    private val trailPhotosOverlayState: TrailPhotosOverlayState,
    private val blockList: CommunityBlockListRepository,
    private val cloudConfig: CommunityCloudConfig,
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
    private val tokenGenerator = AtomicLong(0L)
    private val selectedPhotoIdState = MutableStateFlow(startPhotoId)
    private val revealState = MutableStateFlow(RevealChromeState())
    private val closingState = MutableStateFlow(false)

    private var mirroredPins: List<MapPhotoPinItem> = emptyList()
    private val sharer = CommunityPhotoSharer(viewModelScope, sessionStore, photoShareRepository)

    /** The visible photo's Share, kept apart from the gallery's state so paging never restarts it. */
    val shareState: StateFlow<CommunityPhotoShareState> = sharer.state

    /** Photo the map was asked to show before its pin landed; the hiker's own pin choice drops it. */
    private var pendingFocusPhotoId: String? = null

    @Volatile
    private var previewHandler: TrailPhotosMapInteractionHandler? = null

    private val mapHandler = object : TrailPhotosMapInteractionHandler {
        override fun onTapPhotoPin(pinId: String) {
            pendingFocusPhotoId = null
            trailPhotosOverlayState.selectPhoto(routeKey, pinId)
        }

        override fun onTapPhotoCallout(photoId: String) {
            onOpenFromMapPin(photoId)
        }

        override fun onDismissPhotoCallout() {
            pendingFocusPhotoId = null
            trailPhotosOverlayState.selectPhoto(routeKey, null)
        }

        override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray? =
            previewHandler?.loadThumbnailBytes(photo)
    }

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
        revealState,
        closingState
    ) { photos, selectedId, reveal, isClosing ->
        val index = photos.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
        CommunityPhotoViewerUiState(
            photos = photos,
            currentIndex = index,
            isMapRevealed = reveal.isMapRevealed,
            pendingRevealMapToken = reveal.revealToken,
            pendingExpandFullHeightToken = reveal.expandToken,
            isClosing = isClosing
        )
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
        if (previewRouteKey != null) {
            viewModelScope.launch {
                trailPhotosOverlayState.claims
                    .map { claims -> claims[previewRouteKey]?.let { claim -> claim.overlay.pins to claim.handler } }
                    .distinctUntilChanged()
                    .collect { mirrored ->
                        mirrorPreviewPins(pins = mirrored?.first.orEmpty(), handler = mirrored?.second)
                    }
            }
        }
    }

    fun onSelectIndex(index: Int) {
        val target = currentPhotos().getOrNull(index) ?: return
        if (selectedPhotoIdState.value == target.id) return
        selectedPhotoIdState.value = target.id
        if (revealState.value.isMapRevealed) {
            followPhotoOnMap(target)
        }
    }

    fun onStepPrevious() {
        val current = uiState.value
        if (current.canStepPrevious) {
            onSelectIndex(current.currentIndex - 1)
        }
    }

    fun onStepNext() {
        val current = uiState.value
        if (current.canStepNext) {
            onSelectIndex(current.currentIndex + 1)
        }
    }

    fun onShowOnMap() {
        val photo = currentPhoto() ?: return
        val coordinate = photo.mapCoordinate ?: return
        val bounds = TrailPhotosOverlayState.photoSpotBounds(coordinate)
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = bounds
            )
        )
        focusPhotoPin(photo.id)
        revealState.update {
            it.copy(isMapRevealed = true, revealToken = tokenGenerator.incrementAndGet())
        }
    }

    fun onTapSurface() {
        if (revealState.value.isMapRevealed) {
            pendingFocusPhotoId = null
            trailPhotosOverlayState.selectPhoto(routeKey, null)
            revealState.update {
                it.copy(isMapRevealed = false, expandToken = tokenGenerator.incrementAndGet())
            }
        }
    }

    fun onConsumeRevealMap() {
        revealState.update { it.copy(revealToken = 0L) }
    }

    fun onConsumeExpandFullHeight() {
        revealState.update { it.copy(expandToken = 0L) }
    }

    fun onShare(photo: CommonsTrailPhoto) = sharer.share(photo)

    fun onShareSheetResult(opened: Boolean) = sharer.onShareSheetResult(opened)

    fun onDismissShareFailure() = sharer.dismissFailure()

    /** The report about the visible photo to mail, when it is one another hiker added to the trail. */
    fun report(): CommunityReport? {
        val sharedBy = currentPhoto()?.sharedBy?.takeIf { it.contributionId != null }
        val address = cloudConfig.reportAddress?.takeIf { it.isNotBlank() }
        val listing = sharedBy?.let { sessionStore.listingById(it.listingId) }
        return if (sharedBy != null && address != null && listing != null) {
            CommunityReport(recipient = address, listing = listing, photo = sharedBy)
        } else {
            null
        }
    }

    /**
     * Blocks the hiker who added the visible photo: their photos leave every trail on this device,
     * and the gallery closes, as on iOS.
     */
    fun onBlockSharer() {
        val sharedBy = currentPhoto()?.sharedBy?.takeIf { it.contributionId != null } ?: return
        viewModelScope.launch {
            if (blockList.block(sharedBy.authorId, sharedBy.name)) {
                closingState.value = true
            }
        }
    }

    fun onConsumeClosing() {
        closingState.value = false
    }

    override fun onCleared() {
        trailPhotosOverlayState.clearClaim(routeKey)
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    private fun currentPhotos(): List<CommonsTrailPhoto> = sessionStore.photosForOwner(ownerKey)

    private fun currentPhoto(): CommonsTrailPhoto? {
        val photos = currentPhotos()
        return photos.firstOrNull { it.id == selectedPhotoIdState.value } ?: photos.firstOrNull()
    }

    private fun followPhotoOnMap(photo: CommonsTrailPhoto) {
        focusPhotoPin(photo.id)
        val coordinate = photo.mapCoordinate ?: return
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.MoveTo(
                id = mapClaimCoordinator.nextCommandId(),
                center = coordinate,
                zoom = null
            )
        )
    }

    /** Opens the pin of [photoId], or waits for that pin to land if the preview has not published it yet. */
    private fun focusPhotoPin(photoId: String) {
        trailPhotosOverlayState.selectPhoto(routeKey, photoId)
        pendingFocusPhotoId = photoId.takeIf { mirroredPins.none { pin -> pin.contains(photoId) } }
    }

    /**
     * Opens this gallery at the photo whose pin picture was tapped. A pin standing for several
     * photos at one spot shows its first photo, so a gallery already on another photo of that pin
     * stays where it is.
     */
    private fun onOpenFromMapPin(photoId: String) {
        val photos = currentPhotos()
        val tappedPin = mirroredPins.firstOrNull { it.contains(photoId) }
        val current = currentPhoto()
        val targetId = if (current != null && tappedPin?.contains(current.id) == true) current.id else photoId
        if (photos.none { it.id == targetId }) return
        selectedPhotoIdState.value = targetId
        pendingFocusPhotoId = null
        trailPhotosOverlayState.selectPhoto(routeKey, null)
        revealState.update {
            it.copy(isMapRevealed = false, expandToken = tokenGenerator.incrementAndGet())
        }
    }

    private fun mirrorPreviewPins(pins: List<MapPhotoPinItem>, handler: TrailPhotosMapInteractionHandler?) {
        previewHandler = handler
        mirroredPins = pins
        if (pins.isEmpty()) {
            trailPhotosOverlayState.clearClaim(routeKey)
            return
        }
        val existing = trailPhotosOverlayState.claimFor(routeKey)?.overlay
        val retainedSelection = existing?.selectedPinId?.takeIf { id -> pins.any { it.id == id } }
        trailPhotosOverlayState.setClaim(
            TrailPhotosClaim(
                routeKey = routeKey,
                overlay = MapTrailPhotosOverlay(
                    pins = pins,
                    selectedPinId = retainedSelection,
                    selectionToken = existing?.selectionToken ?: 0L
                ),
                handler = mapHandler
            )
        )
        // A pin landing after Show on Map opens as soon as it arrives, unless the hiker has since
        // opened or closed a pin themselves.
        val focusPhotoId = pendingFocusPhotoId?.takeIf { revealState.value.isMapRevealed } ?: return
        if (pins.any { it.contains(focusPhotoId) }) {
            pendingFocusPhotoId = null
            trailPhotosOverlayState.selectPhoto(routeKey, focusPhotoId)
        }
    }

    private fun initialUiState(startPhotoId: String): CommunityPhotoViewerUiState {
        val photos = sessionStore.photosForOwner(ownerKey)
        val index = photos.indexOfFirst { it.id == startPhotoId }.takeIf { it >= 0 } ?: 0
        return CommunityPhotoViewerUiState(photos = photos, currentIndex = index)
    }

    private data class RevealChromeState(
        val isMapRevealed: Boolean = false,
        val revealToken: Long = 0L,
        val expandToken: Long = 0L
    )

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val INITIAL_CLAIM_DEPTH = 3
    }
}

/**
 * Stateful Navigation 3 entry composable for [CommunityPhotoViewerRoute].
 */
@Composable
fun CommunityPhotoViewerRoute(
    ownerKey: String,
    startPhotoId: String,
    onBack: () -> Unit,
    onRevealMap: () -> Unit,
    onExpandFullHeight: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CommunityPhotoViewerViewModel =
        hiltViewModel<CommunityPhotoViewerViewModel, CommunityPhotoViewerViewModel.Factory>(
            key = "community-photo-viewer-$ownerKey-$startPhotoId"
        ) { factory -> factory.create(ownerKey, startPhotoId) }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var unsentReport by rememberSaveable { mutableStateOf<String?>(null) }

    CommunityPhotoShareEffects(
        state = shareState,
        onShareSheetResult = viewModel::onShareSheetResult,
        onDismissFailure = viewModel::onDismissShareFailure
    )
    LaunchedEffect(uiState.pendingRevealMapToken) {
        if (uiState.pendingRevealMapToken > 0L) {
            onRevealMap()
            viewModel.onConsumeRevealMap()
        }
    }
    LaunchedEffect(uiState.pendingExpandFullHeightToken) {
        if (uiState.pendingExpandFullHeightToken > 0L) {
            onExpandFullHeight()
            viewModel.onConsumeExpandFullHeight()
        }
    }
    LaunchedEffect(uiState.isClosing) {
        if (uiState.isClosing) {
            viewModel.onConsumeClosing()
            onBack()
        }
    }
    unsentReport?.let { text ->
        CommunityReportFallbackDialog(reportText = text, onDismiss = { unsentReport = null })
    }

    CommunityPhotoViewerScreen(
        uiState = uiState,
        onSelectIndex = viewModel::onSelectIndex,
        onStepPrevious = viewModel::onStepPrevious,
        onStepNext = viewModel::onStepNext,
        onShowOnMap = viewModel::onShowOnMap,
        onShare = viewModel::onShare,
        onTapSurface = viewModel::onTapSurface,
        onBack = onBack,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        modifier = modifier,
        onReport = {
            viewModel.report()?.let { report ->
                if (!openCommunityReport(context, report)) unsentReport = report.plainText
            }
        },
        onBlock = viewModel::onBlockSharer
    )
}

/**
 * Stateless full-screen dark photograph viewer for a trail's Wikimedia Commons photos and the
 * photos hikers shared, used by the app and screenshot tests.
 */
@Suppress("LongParameterList")
@Composable
fun CommunityPhotoViewerScreen(
    uiState: CommunityPhotoViewerUiState,
    onSelectIndex: (Int) -> Unit,
    onStepPrevious: () -> Unit,
    onStepNext: () -> Unit,
    onShowOnMap: () -> Unit,
    onShare: (CommonsTrailPhoto) -> Unit,
    onTapSurface: () -> Unit,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    onReport: () -> Unit = {},
    onBlock: () -> Unit = {}
) {
    var licenseDialogCredit by remember { mutableStateOf<CommonsPhotoCredit?>(null) }

    Surface(
        color = Color.Black,
        contentColor = Color.White,
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val creditPlacement = PhotoCreditPlacement.resolve(
                viewportWidth = maxWidth.value,
                viewportHeight = maxHeight.value
            )

            CommunityPhotoPager(
                uiState = uiState,
                onSelectIndex = onSelectIndex,
                onTapSurface = onTapSurface
            )

            CommunityPhotoViewerTopBar(
                uiState = uiState,
                onBack = onBack,
                onShowOnMap = onShowOnMap,
                onShare = onShare,
                onReport = onReport,
                onBlock = onBlock,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
            )

            CommunityPhotoViewerOverlayChrome(
                uiState = uiState,
                creditPlacement = creditPlacement,
                onStepPrevious = onStepPrevious,
                onStepNext = onStepNext,
                onOpenLicense = { credit -> licenseDialogCredit = credit },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        }
    }

    licenseDialogCredit?.let { credit ->
        CommonsLicenseDialog(
            credit = credit,
            onOpenUrl = onOpenUrl,
            onDismiss = { licenseDialogCredit = null }
        )
    }
}

@Composable
private fun CommunityPhotoPager(
    uiState: CommunityPhotoViewerUiState,
    onSelectIndex: (Int) -> Unit,
    onTapSurface: () -> Unit
) {
    val photos = uiState.photos
    if (photos.isEmpty()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { onTapSurface() } }
        ) {
            Text(
                text = stringResource(R.string.community_photo_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.8f),
                textAlign = TextAlign.Center
            )
        }
        return
    }
    val initialPage = uiState.currentIndex.coerceIn(0, photos.lastIndex)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { photos.size })
    var lastReportedPage by remember { mutableIntStateOf(initialPage) }

    LaunchedEffect(uiState.currentIndex, photos.size) {
        val target = uiState.currentIndex.coerceIn(0, photos.lastIndex)
        if (pagerState.currentPage != target) {
            lastReportedPage = target
            pagerState.animateScrollToPage(target)
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .collect { page ->
                if (page != lastReportedPage) {
                    lastReportedPage = page
                    onSelectIndex(page)
                }
            }
    }

    HorizontalPager(
        state = pagerState,
        key = { index -> photos[index].id },
        modifier = Modifier.fillMaxSize()
    ) { page ->
        CommunityPhotoPagerPage(photo = photos[page], onTapSurface = onTapSurface)
    }
}

@Composable
private fun CommunityPhotoPagerPage(photo: CommonsTrailPhoto, onTapSurface: () -> Unit) {
    val bitmap = rememberDecodedFileBitmap(photo.localFilePath, DISPLAY_MAX_EDGE_PX)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { onTapSurface() } }
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = CommunityFormatters.formatCreditLine(LocalContext.current, photo.credit),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Photo),
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.size(BrokenPhotoIconSize)
                )
                Text(
                    text = stringResource(R.string.community_photo_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f)
                )
            }
        }
    }
}

@Composable
private fun CommunityPhotoViewerTopBar(
    uiState: CommunityPhotoViewerUiState,
    onBack: () -> Unit,
    onShowOnMap: () -> Unit,
    onShare: (CommonsTrailPhoto) -> Unit,
    onReport: () -> Unit,
    onBlock: () -> Unit,
    modifier: Modifier = Modifier
) {
    val current = uiState.currentPhoto
    val titleText = viewerTopBarTitle(uiState)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = TOP_BAR_SCRIM_ALPHA))
            .padding(horizontal = 4.dp, vertical = 4.dp)
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .defaultMinSize(minWidth = ViewerTouchTarget, minHeight = ViewerTouchTarget)
                .testTag(OpenHikesTestTags.COMMUNITY_PHOTO_VIEWER_BACK)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ArrowBack),
                contentDescription = stringResource(R.string.community_preview_back),
                tint = Color.White
            )
        }
        Text(
            text = titleText,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (current != null) {
            CommunityPhotoViewerActions(
                photo = current,
                onShowOnMap = onShowOnMap,
                onShare = onShare,
                onReport = onReport,
                onBlock = onBlock
            )
        }
    }
}

/**
 * The viewer's actions on [photo]: Show on Map when it has a spot, More with Report and Block when
 * another hiker added it to the trail, and Share for a Commons file.
 */
@Composable
private fun CommunityPhotoViewerActions(
    photo: CommonsTrailPhoto,
    onShowOnMap: () -> Unit,
    onShare: (CommonsTrailPhoto) -> Unit,
    onReport: () -> Unit,
    onBlock: () -> Unit
) {
    if (photo.mapCoordinate != null) {
        IconButton(
            onClick = onShowOnMap,
            modifier = Modifier
                .defaultMinSize(minWidth = ViewerTouchTarget, minHeight = ViewerTouchTarget)
                .testTag(OpenHikesTestTags.COMMUNITY_PHOTO_SHOW_ON_MAP)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Map),
                contentDescription = stringResource(R.string.community_photo_show_on_map),
                tint = Color.White
            )
        }
    }
    val sharedBy = photo.sharedBy
    if (sharedBy?.contributionId != null) {
        CommunityModerationMenu(
            reportLabel = stringResource(R.string.community_report_photo),
            authorName = sharedBy.name,
            blockMessage = stringResource(R.string.community_block_photo_message),
            onReport = onReport,
            onBlock = onBlock,
            tint = Color.White,
            moreTestTag = PublishedHikeTestTags.COMMUNITY_PHOTO_MORE
        )
    }
    // A photo a hiker shared carries no license to pass it on, so only Commons files are shared.
    if (!photo.isShared) {
        IconButton(
            onClick = { onShare(photo) },
            modifier = Modifier
                .defaultMinSize(minWidth = ViewerTouchTarget, minHeight = ViewerTouchTarget)
                .testTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Share),
                contentDescription = stringResource(R.string.community_photo_share),
                tint = Color.White
            )
        }
    }
}

@Composable
private fun viewerTopBarTitle(uiState: CommunityPhotoViewerUiState): String {
    val current = uiState.currentPhoto
    return if (current != null && uiState.photos.isNotEmpty()) {
        val author = current.credit.author?.trim()?.takeIf(String::isNotEmpty)
        if (author != null) {
            stringResource(
                R.string.community_photo_viewer_title_with_author,
                uiState.currentIndex + 1,
                uiState.photos.size,
                author
            )
        } else {
            stringResource(
                R.string.community_photo_viewer_title_plain,
                uiState.currentIndex + 1,
                uiState.photos.size
            )
        }
    } else {
        stringResource(R.string.commons_photo_title)
    }
}

@Composable
private fun CommunityPhotoViewerOverlayChrome(
    uiState: CommunityPhotoViewerUiState,
    creditPlacement: PhotoCreditPlacement,
    onStepPrevious: () -> Unit,
    onStepNext: () -> Unit,
    onOpenLicense: (CommonsPhotoCredit) -> Unit,
    modifier: Modifier = Modifier
) {
    val current = uiState.currentPhoto
    val hasMultiple = uiState.photos.size > 1
    if (creditPlacement == PhotoCreditPlacement.BESIDE) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 16.dp)
        ) {
            if (current != null) {
                CommonsLicenseCreditPill(
                    credit = current.credit,
                    maxLines = 2,
                    onClick = { onOpenLicense(current.credit) },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .widthIn(max = BesideCreditMaxWidth)
                )
            }
            ViewerStepControls(
                visible = hasMultiple,
                canStepPrevious = uiState.canStepPrevious,
                canStepNext = uiState.canStepNext,
                onStepPrevious = onStepPrevious,
                onStepNext = onStepNext,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    } else {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            if (current != null) {
                CommonsLicenseCreditPill(
                    credit = current.credit,
                    maxLines = 1,
                    onClick = { onOpenLicense(current.credit) }
                )
            }
            ViewerStepControls(
                visible = hasMultiple,
                canStepPrevious = uiState.canStepPrevious,
                canStepNext = uiState.canStepNext,
                onStepPrevious = onStepPrevious,
                onStepNext = onStepNext
            )
        }
    }
}

@Composable
private fun ViewerStepControls(
    visible: Boolean,
    canStepPrevious: Boolean,
    canStepNext: Boolean,
    onStepPrevious: () -> Unit,
    onStepNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rowModifier = if (visible) {
        modifier
    } else {
        modifier
            .alpha(0f)
            .clearAndSetSemantics {}
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier
    ) {
        ViewerStepButton(
            iconRes = OpenHikesIcons.ChevronLeft,
            contentDescription = stringResource(R.string.community_photo_previous),
            enabled = visible && canStepPrevious,
            testTag = OpenHikesTestTags.PREVIOUS_PHOTO_BUTTON,
            onClick = onStepPrevious
        )
        ViewerStepButton(
            iconRes = OpenHikesIcons.ChevronRight,
            contentDescription = stringResource(R.string.community_photo_next),
            enabled = visible && canStepNext,
            testTag = OpenHikesTestTags.NEXT_PHOTO_BUTTON,
            onClick = onStepNext
        )
    }
}

@Composable
private fun ViewerStepButton(
    iconRes: Int,
    contentDescription: String,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = Color.Black.copy(alpha = CONTROL_SCRIM_ALPHA),
            contentColor = Color.White,
            disabledContainerColor = Color.Black.copy(alpha = DISABLED_ICON_ALPHA),
            disabledContentColor = Color.White.copy(alpha = DISABLED_ICON_ALPHA)
        ),
        modifier = Modifier
            .defaultMinSize(minWidth = ViewerTouchTarget, minHeight = ViewerTouchTarget)
            .testTag(testTag)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription
        )
    }
}

@Composable
internal fun CommonsLicenseCreditPill(
    credit: CommonsPhotoCredit,
    maxLines: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = CommunityFormatters.formatCreditLine(LocalContext.current, credit)
    // A photo a hiker shared has a name and no license, so there is no license sheet to open.
    if (credit.license.name.isBlank()) {
        Surface(
            shape = CircleShape,
            color = Color.Black.copy(alpha = CONTROL_SCRIM_ALPHA),
            contentColor = Color.White,
            modifier = modifier
                .defaultMinSize(minHeight = ViewerTouchTarget)
                .testTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        return
    }
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Black.copy(alpha = CONTROL_SCRIM_ALPHA),
        contentColor = Color.White,
        modifier = modifier
            .defaultMinSize(minHeight = ViewerTouchTarget)
            .testTag(OpenHikesTestTags.PHOTO_LICENSE_CREDIT)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun CommonsLicenseDialog(credit: CommonsPhotoCredit, onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.community_photo_license_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                credit.author?.takeIf(String::isNotBlank)?.let { author ->
                    Text(
                        text = stringResource(R.string.community_photo_license_author, author),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(
                    text = stringResource(R.string.community_photo_license_name, credit.license.name),
                    style = MaterialTheme.typography.bodyMedium
                )
                TextButton(
                    onClick = { onOpenUrl(credit.license.sourceUrl) },
                    modifier = Modifier.defaultMinSize(minHeight = ViewerTouchTarget)
                ) {
                    Text(text = stringResource(R.string.community_photo_view_on_commons))
                }
                credit.license.url?.takeIf(String::isNotBlank)?.let { licenseUrl ->
                    TextButton(
                        onClick = { onOpenUrl(licenseUrl) },
                        modifier = Modifier.defaultMinSize(minHeight = ViewerTouchTarget)
                    ) {
                        Text(text = stringResource(R.string.community_photo_view_license, credit.license.name))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = ViewerTouchTarget)
            ) {
                Text(text = stringResource(R.string.community_photo_close))
            }
        }
    )
}
