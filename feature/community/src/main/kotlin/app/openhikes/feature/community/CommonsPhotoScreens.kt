package app.openhikes.feature.community

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsAreaPhotoGroup
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.rememberFocusReturn
import app.openhikes.core.ui.format.coordinateText
import app.openhikes.core.ui.navigation.CommonsPhotoDetailRoute
import app.openhikes.core.ui.testing.OpenHikesTestTags
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private val DetailTouchTarget = 48.dp
private val DetailCardCorner = 24.dp
private val HeroPhotoHeight = 240.dp
private val GridTileCorner = 14.dp
private val GridTileMinSize = 112.dp
private const val HERO_DECODE_MAX_PX = 1440
private const val GRID_DECODE_MAX_PX = 420

/**
 * Immutable UI state for [CommonsPhotoDetailScreen].
 */
data class CommonsPhotoDetailUiState(val photo: CommonsTrailPhoto? = null, val placeName: String? = null)

/**
 * Scoped ViewModel for [CommonsPhotoDetailRoute].
 */
@HiltViewModel(assistedFactory = CommonsPhotoDetailViewModel.Factory::class)
class CommonsPhotoDetailViewModel @AssistedInject constructor(
    @Assisted private val photoId: String,
    private val sessionStore: CommunitySessionStore,
    private val stopPlaceSearchSource: StopPlaceSearchSource,
    private val trailDraftOverlayState: TrailDraftOverlayState,
    private val mapClaimCoordinator: MapClaimCoordinator,
    photoShareRepository: PhotoShareRepository
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(photoId: String): CommonsPhotoDetailViewModel
    }

    private val routeKey = CommonsPhotoDetailRoute(photoId)
    private val placeNameState = MutableStateFlow<String?>(null)
    private val sharer = CommunityPhotoSharer(viewModelScope, sessionStore, photoShareRepository)

    /** The photo's Share, prepared here so a rotation while the copy is written opens one sheet. */
    val shareState: StateFlow<CommunityPhotoShareState> = sharer.state

    private val photoFlow = sessionStore.snapshot
        .map { snapshot -> snapshot.areaPhotos.firstOrNull { it.id == photoId } }
        .distinctUntilChanged()

    val uiState: StateFlow<CommonsPhotoDetailUiState> = combine(
        photoFlow,
        placeNameState
    ) { photo, placeName ->
        CommonsPhotoDetailUiState(photo = photo, placeName = placeName)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = CommonsPhotoDetailUiState(photo = sessionStore.areaPhotoById(photoId))
    )

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                selectedHikeId = null
            )
        )
        viewModelScope.launch {
            val photo = sessionStore.areaPhotoById(photoId) ?: return@launch
            val resolved = runCatching { stopPlaceSearchSource.reverseName(photo.coordinate) }
                .onFailure { error -> if (error is CancellationException) throw error }
                .getOrNull()
                ?.takeIf(String::isNotBlank)
            placeNameState.value = resolved
        }
    }

    fun onPlanTrailHere(onNavigateToTrailMaker: () -> Unit) {
        val photo = uiState.value.photo ?: return
        // No name, as on iOS: the header's address is a geocoder's guess, and Trail Maker names an
        // unnamed stop from the hut or summit standing there before it asks for an address.
        trailDraftOverlayState.requestPlanDestination(coordinate = photo.coordinate)
        onNavigateToTrailMaker()
    }

    fun onShowOnMap(onCollapseSheet: () -> Unit) {
        val photo = uiState.value.photo ?: return
        val bounds = TrailPhotosOverlayState.photoSpotBounds(photo.coordinate)
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = bounds
            )
        )
        onCollapseSheet()
    }

    fun onShare(photo: CommonsTrailPhoto) = sharer.share(photo)

    fun onShareSheetResult(opened: Boolean) = sharer.onShareSheetResult(opened)

    fun onDismissShareFailure() = sharer.dismissFailure()

    override fun onCleared() {
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L
        private const val INITIAL_CLAIM_DEPTH = 2
    }
}

/**
 * Scoped ViewModel for [CommonsPhotoGroupRoute].
 */
@HiltViewModel(assistedFactory = CommonsPhotoGroupViewModel.Factory::class)
class CommonsPhotoGroupViewModel @AssistedInject constructor(
    @Assisted private val groupId: String,
    sessionStore: CommunitySessionStore
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(groupId: String): CommonsPhotoGroupViewModel
    }

    val group: StateFlow<CommonsAreaPhotoGroup?> = sessionStore.snapshot
        .map { snapshot -> snapshot.areaPhotoGroups.firstOrNull { it.id == groupId } }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = sessionStore.areaPhotoGroupById(groupId)
        )

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/**
 * Stateful Navigation 3 entry composable for [CommonsPhotoDetailRoute].
 */
@Composable
fun CommonsPhotoDetailRoute(
    photoId: String,
    onBack: () -> Unit,
    onOpenViewer: (photoId: String) -> Unit,
    onNavigateToTrailMaker: () -> Unit,
    onCollapseSheet: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CommonsPhotoDetailViewModel =
        hiltViewModel<CommonsPhotoDetailViewModel, CommonsPhotoDetailViewModel.Factory>(
            key = "commons-photo-detail-$photoId"
        ) { factory -> factory.create(photoId) }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val shareState by viewModel.shareState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    CommunityPhotoShareEffects(
        state = shareState,
        onShareSheetResult = viewModel::onShareSheetResult,
        onDismissFailure = viewModel::onDismissShareFailure
    )
    CommonsPhotoDetailScreen(
        uiState = uiState,
        onBack = onBack,
        onOpenViewer = { photo -> onOpenViewer(photo.id) },
        onPlanTrailHere = { viewModel.onPlanTrailHere(onNavigateToTrailMaker) },
        onShowOnMap = { viewModel.onShowOnMap(onCollapseSheet) },
        onShare = viewModel::onShare,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        modifier = modifier
    )
}

/**
 * Stateless detail card for a single area Wikimedia Commons photograph.
 */
@Composable
fun CommonsPhotoDetailScreen(
    uiState: CommonsPhotoDetailUiState,
    onBack: () -> Unit,
    onOpenViewer: (CommonsTrailPhoto) -> Unit,
    onPlanTrailHere: () -> Unit,
    onShowOnMap: () -> Unit,
    onShare: (CommonsTrailPhoto) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var licenseCredit by remember { mutableStateOf<CommonsPhotoCredit?>(null) }
    val photo = uiState.photo

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.COMMONS_PHOTO_SCREEN)
    ) {
        CommonsSimpleTopBar(
            title = stringResource(R.string.commons_photo_title),
            backTestTag = OpenHikesTestTags.COMMONS_PHOTO_BACK,
            onBack = onBack
        )
        if (photo == null) {
            CommonsPhotoMissingState()
        } else {
            CommonsPhotoDetailBody(
                photo = photo,
                placeName = uiState.placeName,
                onOpenViewer = { onOpenViewer(photo) },
                onOpenLicense = { licenseCredit = photo.credit },
                onPlanTrailHere = onPlanTrailHere,
                onShowOnMap = onShowOnMap,
                onShare = { onShare(photo) }
            )
        }
    }

    licenseCredit?.let { credit ->
        CommonsLicenseDialog(
            credit = credit,
            onOpenUrl = onOpenUrl,
            onDismiss = { licenseCredit = null }
        )
    }
}

@Composable
private fun CommonsPhotoDetailBody(
    photo: CommonsTrailPhoto,
    placeName: String?,
    onOpenViewer: () -> Unit,
    onOpenLicense: () -> Unit,
    onPlanTrailHere: () -> Unit,
    onShowOnMap: () -> Unit,
    onShare: () -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        CommonsHeroPhoto(photo = photo, onOpenViewer = onOpenViewer, onOpenLicense = onOpenLicense)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.commons_photo_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            val subtitle = if (photo.capturedAtEpochMillis > 0L) {
                stringResource(
                    R.string.commons_photo_taken_on,
                    CommunityFormatters.formatDate(photo.capturedAtEpochMillis)
                )
            } else {
                stringResource(R.string.commons_photo_source_name)
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        CommonsPhotoActionButtons(
            onPlanTrailHere = onPlanTrailHere,
            onShowOnMap = onShowOnMap,
            onShare = onShare
        )
        CommonsPhotoLocationCard(
            placeName = placeName,
            coordinateLabel = coordinateText(photo.coordinate)
        )
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommonsPhotoActionButtons(onPlanTrailHere: () -> Unit, onShowOnMap: () -> Unit, onShare: () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        FilledTonalButton(
            onClick = onPlanTrailHere,
            modifier = Modifier
                .defaultMinSize(minHeight = DetailTouchTarget)
                .testTag(OpenHikesTestTags.COMMONS_PHOTO_PLAN_TRAIL)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Route),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.commons_photo_plan_trail))
        }
        OutlinedButton(
            onClick = onShowOnMap,
            modifier = Modifier
                .defaultMinSize(minHeight = DetailTouchTarget)
                .testTag(OpenHikesTestTags.COMMONS_PHOTO_SHOW_ON_MAP)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Map),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.community_photo_show_on_map))
        }
        OutlinedButton(
            onClick = onShare,
            modifier = Modifier
                .defaultMinSize(minHeight = DetailTouchTarget)
                .testTag(OpenHikesTestTags.COMMONS_PHOTO_SHARE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Share),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.community_photo_share))
        }
    }
}

@Composable
private fun CommonsPhotoMissingState() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
    ) {
        Text(
            text = stringResource(R.string.commons_photo_missing),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CommonsHeroPhoto(photo: CommonsTrailPhoto, onOpenViewer: () -> Unit, onOpenLicense: () -> Unit) {
    val bitmap = rememberDecodedFileBitmap(photo.localFilePath, HERO_DECODE_MAX_PX)
    val context = LocalContext.current
    val creditLabel = CommunityFormatters.formatCreditLine(context, photo.credit)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(HeroPhotoHeight)
            .clip(RoundedCornerShape(DetailCardCorner))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onOpenViewer)
                .semantics {
                    role = Role.Button
                    contentDescription = creditLabel
                }
                .testTag(OpenHikesTestTags.COMMONS_PHOTO_HEADER)
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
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
        CommonsLicenseCreditPill(
            credit = photo.credit,
            maxLines = 1,
            onClick = onOpenLicense,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(12.dp)
        )
    }
}

@Composable
private fun CommonsPhotoLocationCard(placeName: String?, coordinateLabel: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.commons_photo_location_heading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(DetailCardCorner),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (!placeName.isNullOrBlank()) {
                    LocationRow(
                        label = stringResource(R.string.commons_photo_address_label),
                        value = placeName
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
                LocationRow(
                    label = stringResource(R.string.commons_photo_coordinates_label),
                    value = coordinateLabel
                )
            }
        }
    }
}

@Composable
private fun LocationRow(label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * Stateful Navigation 3 entry composable for [CommonsPhotoGroupRoute].
 */
@Composable
fun CommonsPhotoGroupRoute(
    groupId: String,
    onBack: () -> Unit,
    onOpenPhoto: (photoId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CommonsPhotoGroupViewModel =
        hiltViewModel<CommonsPhotoGroupViewModel, CommonsPhotoGroupViewModel.Factory>(
            key = "commons-photo-group-$groupId"
        ) { factory -> factory.create(groupId) }
) {
    val group by viewModel.group.collectAsStateWithLifecycle()
    CommonsPhotoGroupScreen(
        group = group,
        onBack = onBack,
        onOpenPhoto = { photo -> onOpenPhoto(photo.id) },
        modifier = modifier
    )
}

/**
 * Stateless adaptive grid picker for a cluster of area Wikimedia Commons photographs.
 */
@Composable
fun CommonsPhotoGroupScreen(
    group: CommonsAreaPhotoGroup?,
    onBack: () -> Unit,
    onOpenPhoto: (CommonsTrailPhoto) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_SCREEN)
    ) {
        CommonsSimpleTopBar(
            title = stringResource(R.string.commons_photo_group_title),
            backTestTag = OpenHikesTestTags.COMMONS_PHOTO_GROUP_BACK,
            onBack = onBack
        )
        if (group == null || group.photos.isEmpty()) {
            CommonsPhotoMissingState()
        } else {
            CommonsPhotoGroupGrid(group = group, onOpenPhoto = onOpenPhoto)
        }
    }
}

@Composable
private fun CommonsPhotoGroupGrid(group: CommonsAreaPhotoGroup, onOpenPhoto: (CommonsTrailPhoto) -> Unit) {
    val yearSubtitle = formatGroupYearSubtitle(
        photos = group.photos,
        sourceName = stringResource(R.string.commons_photo_source_name)
    )
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = GridTileMinSize),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "group-header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                Text(
                    text = pluralStringResource(R.plurals.commons_photo_group_count, group.count, group.count),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = yearSubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        itemsIndexed(items = group.photos, key = { _, photo -> photo.id }) { index, photo ->
            CommonsGroupPhotoTile(photo = photo, index = index, onClick = { onOpenPhoto(photo) })
        }
        item(span = { GridItemSpan(maxLineSpan) }, key = "group-attribution") {
            Text(
                text = stringResource(R.string.commons_photo_group_attribution),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 8.dp, bottom = 16.dp)
                    .testTag(OpenHikesTestTags.COMMONS_PHOTO_GROUP_ATTRIBUTION)
            )
        }
    }
}

@Composable
private fun CommonsGroupPhotoTile(photo: CommonsTrailPhoto, index: Int, onClick: () -> Unit) {
    val focusReturn = rememberFocusReturn()
    val bitmap = rememberDecodedFileBitmap(photo.localFilePath, GRID_DECODE_MAX_PX)
    val context = LocalContext.current
    val credit = CommunityFormatters.formatCreditLine(context, photo.credit)
    val spoken = if (photo.capturedAtEpochMillis > 0L) {
        stringResource(
            R.string.commons_photo_group_tile_cd,
            credit,
            CommunityFormatters.formatDate(photo.capturedAtEpochMillis)
        )
    } else {
        credit
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(GridTileCorner))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(focusReturn.modifier)
            .clickable {
                focusReturn.opening()
                onClick()
            }
            .semantics {
                role = Role.Button
                contentDescription = spoken
            }
            .testTag(OpenHikesTestTags.commonsPhotoGroupTile(index))
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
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

@Composable
private fun CommonsSimpleTopBar(title: String, backTestTag: String, onBack: () -> Unit) {
    SheetHeader(
        title = title,
        navigation = SheetHeaderNavigation.CLOSE,
        onNavigate = onBack,
        navigationTestTag = backTestTag
    )
}

private fun formatGroupYearSubtitle(photos: List<CommonsTrailPhoto>, sourceName: String): String {
    val zone = ZoneId.systemDefault()
    val years = photos.mapNotNull { photo ->
        photo.capturedAtEpochMillis.takeIf { it > 0L }?.let { millis ->
            Instant.ofEpochMilli(millis).atZone(zone).year
        }
    }
    if (years.isEmpty()) return sourceName
    val earliest = years.min()
    val latest = years.max()
    val span = if (earliest == latest) "$earliest" else "$earliest–$latest"
    return "$span · $sourceName"
}
