package app.openhikes.feature.places

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.components.PlaceFilterSaveBanner
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.TrailPlaceKindChips
import app.openhikes.core.ui.testing.OpenHikesTestTags

private const val ITEMS_ABOVE_PLACES = 2

@Suppress("LongParameterList")
@Composable
fun PlacesNearbyRoute(
    hikeId: HikeId,
    initialLatitude: Double?,
    initialLongitude: Double?,
    onBack: () -> Unit,
    onAddOwnPlace: (GeoCoordinate) -> Unit,
    modifier: Modifier = Modifier,
    onOpenPhoto: (String) -> Unit = {},
    isOnTop: Boolean = true,
    viewModel: PlacesNearbyViewModel = hiltViewModel<PlacesNearbyViewModel, PlacesNearbyViewModel.Factory>(
        key = "${hikeId.value}:nearby"
    ) { factory ->
        factory.create(hikeId.value, initialLatitude, initialLongitude)
    },
    openShareSheet: (android.content.Context, PendingPlaceShare) -> Boolean = ::sharePlace
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingLongPressCoordinate by viewModel.pendingLongPressCoordinate.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(pendingLongPressCoordinate) {
        val coord = pendingLongPressCoordinate ?: return@LaunchedEffect
        viewModel.consumeLongPressCoordinate()
        onAddOwnPlace(coord)
    }

    LaunchedEffect(uiState.pendingShare) {
        if (uiState.pendingShare == null) return@LaunchedEffect
        val pending = viewModel.claimShare() ?: return@LaunchedEffect
        viewModel.onShareSheetResult(openShareSheet(context, pending))
    }

    PlacesNearbyScreen(
        uiState = uiState,
        onBack = onBack,
        onToggleSymbol = viewModel::onToggleSymbol,
        onRetryFilterSave = viewModel::onRetryFilterSave,
        onDismissFilterSaveError = viewModel::onDismissFilterSaveError,
        onRetry = viewModel::onRetry,
        onOpenPlace = viewModel::onSelectPlace,
        onAddPlace = viewModel::onAddPlace,
        onCloseCard = viewModel::onCloseCard,
        onShareCard = viewModel::onRequestShareCard,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        onDismissSaveRefusal = viewModel::onDismissSaveRefusal,
        onDismissShareFailure = viewModel::onDismissShareFailure,
        onTakeCardPhoto = {
            val place = uiState.selectedCard?.row?.place ?: return@PlacesNearbyScreen
            viewModel.onTakeCardPhoto(place.id, place.coordinate)
        },
        onAddCardPhotos = {
            val place = uiState.selectedCard?.row?.place ?: return@PlacesNearbyScreen
            viewModel.onAddCardPhotos(place.id, place.coordinate)
        },
        onOpenPhoto = onOpenPhoto,
        loadPhotoThumbnailBytes = viewModel::loadPhotoThumbnailBytes,
        isOnTop = isOnTop,
        modifier = modifier
    )
}

@Suppress("LongParameterList")
@Composable
fun PlacesNearbyScreen(
    uiState: PlacesNearbyUiState,
    onBack: () -> Unit,
    onToggleSymbol: (TrailPlaceSymbol, Boolean) -> Unit,
    onRetry: () -> Unit,
    onOpenPlace: (String) -> Unit,
    onAddPlace: (String) -> Unit,
    onCloseCard: () -> Unit,
    onShareCard: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDismissSaveRefusal: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissShareFailure: () -> Unit = {},
    onRetryFilterSave: () -> Unit = {},
    onDismissFilterSaveError: () -> Unit = {},
    onTakeCardPhoto: () -> Unit = {},
    onAddCardPhotos: () -> Unit = {},
    onOpenPhoto: (String) -> Unit = {},
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray? = { null },
    isOnTop: Boolean = true
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.PLACES_NEARBY_SCREEN)
    ) {
        val selected = uiState.selectedCard
        val listReturn = rememberPlaceListReturn()
        if (selected != null) {
            // While another screen fades in over this one, Back is for that screen already.
            BackHandler(enabled = isOnTop, onBack = onCloseCard)
            PlaceAroundCardOverlay(
                row = selected.row,
                isOnHike = selected.isOnHike,
                distanceUnit = uiState.distanceUnit,
                wikidataPlace = selected.wikidataPlace,
                onAdd = { onAddPlace(selected.row.id) },
                onShare = onShareCard,
                onClose = onCloseCard,
                onOpenUrl = onOpenUrl,
                photos = selected.photos,
                loadPhotoThumbnailBytes = loadPhotoThumbnailBytes,
                onTakePhoto = onTakeCardPhoto,
                onAddPhotos = onAddCardPhotos,
                onOpenPhoto = onOpenPhoto
            )
        } else {
            ReturningPlaceList(listReturn, itemOf = uiState::listItemOf) {
                PlacesNearbyListContent(
                    uiState = uiState,
                    listReturn = listReturn,
                    onBack = onBack,
                    onToggleSymbol = onToggleSymbol,
                    onRetryFilterSave = onRetryFilterSave,
                    onDismissFilterSaveError = onDismissFilterSaveError,
                    onRetry = onRetry,
                    onOpenPlace = onOpenPlace,
                    onAddPlace = onAddPlace
                )
            }
        }
    }

    if (uiState.showSaveRefusal) {
        PlaceSaveRefusalDialog(onDismiss = onDismissSaveRefusal)
    }
    if (uiState.showShareFailure) {
        PlaceShareFailureDialog(onDismiss = onDismissShareFailure)
    }
}

@Suppress("LongParameterList")
@Composable
private fun PlacesNearbyListContent(
    uiState: PlacesNearbyUiState,
    listReturn: PlaceListReturn,
    onBack: () -> Unit,
    onToggleSymbol: (TrailPlaceSymbol, Boolean) -> Unit,
    onRetryFilterSave: () -> Unit,
    onDismissFilterSaveError: () -> Unit,
    onRetry: () -> Unit,
    onOpenPlace: (String) -> Unit,
    onAddPlace: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        SheetHeader(
            title = stringResource(R.string.places_screen_title_nearby),
            navigation = SheetHeaderNavigation.CLOSE,
            onNavigate = onBack,
            navigationTestTag = OpenHikesTestTags.PLACES_NEARBY_BACK
        )
        LazyColumn(
            state = listReturn.listState,
            contentPadding = PaddingValues(PlaceScreenPadding),
            verticalArrangement = Arrangement.spacedBy(PlaceSectionSpacing),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(listReturn.modifier)
        ) {
            item(key = "chips") {
                TrailPlaceKindChips(
                    shownSymbols = uiState.shownSymbols,
                    onToggleSymbol = onToggleSymbol
                )
            }
            if (uiState.failedFilterSymbols.isNotEmpty()) {
                item(key = "filter_save_error") {
                    PlaceFilterSaveBanner(
                        failedSymbols = uiState.failedFilterSymbols,
                        onRetry = onRetryFilterSave,
                        onDismiss = onDismissFilterSaveError
                    )
                }
            }
            item(key = "status") {
                PlacesNearbyStatusBlock(uiState = uiState, onRetry = onRetry)
            }
            if (uiState.entries.isNotEmpty()) {
                item(key = "list") {
                    PlacesNearbyEntriesCard(
                        uiState = uiState,
                        listReturn = listReturn,
                        onOpenPlace = onOpenPlace,
                        onAddPlace = onAddPlace
                    )
                }
            }
            item(key = "footer") {
                Text(
                    text = stringResource(R.string.places_nearby_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * The item of the list that holds the row of [rowKey], in the order [PlacesNearbyListContent] draws
 * them: the kinds, a filter that could not be saved, the status, and the places.
 */
private fun PlacesNearbyUiState.listItemOf(rowKey: String): Int? {
    if (entries.none { it.entry.rowKey == rowKey }) return null
    return if (failedFilterSymbols.isEmpty()) ITEMS_ABOVE_PLACES else ITEMS_ABOVE_PLACES + 1
}

@Composable
private fun PlacesNearbyEntriesCard(
    uiState: PlacesNearbyUiState,
    listReturn: PlaceListReturn,
    onOpenPlace: (String) -> Unit,
    onAddPlace: (String) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(PlaceCardCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.PLACES_NEARBY_LIST)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            uiState.entries.forEachIndexed { index, item ->
                key(item.entry.rowKey) {
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    TrailPlaceAroundListRow(
                        entry = item.entry,
                        distanceUnit = uiState.distanceUnit,
                        listReturn = listReturn,
                        overrideDistanceMeters = item.meters,
                        onOpen = { onOpenPlace(item.id) },
                        onAdd = { onAddPlace(item.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PlacesNearbyStatusBlock(uiState: PlacesNearbyUiState, onRetry: () -> Unit) {
    when {
        uiState.isSearching -> PlacesNearbySearchingRow()
        uiState.outage != null && uiState.entries.isEmpty() -> PlacesNearbyFailedCard(uiState.outage, onRetry)
        uiState.outage != null -> PlacesNearbyOutageRow(uiState.outage)
        uiState.hasAnsweredEmpty -> PlacesNearbyInfoCard(
            title = stringResource(R.string.places_around_empty_title),
            message = stringResource(R.string.places_nearby_empty_message)
        )
        uiState.entries.isEmpty() && uiState.isZoomedOutTooFar -> PlacesNearbyInfoCard(
            title = stringResource(R.string.places_nearby_zoom_in_title),
            message = stringResource(R.string.places_nearby_zoom_in_message)
        )
    }
}

@Composable
private fun PlacesNearbySearchingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.PLACES_NEARBY_SEARCHING)
    ) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(
            text = stringResource(R.string.places_nearby_searching),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PlacesNearbyFailedCard(outage: app.openhikes.core.model.PlaceSearchOutage, onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(PlaceCardCornerRadius),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = stringResource(R.string.places_search_failed_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            Text(
                text = outageMessage(outage),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Button(onClick = onRetry) {
                Text(text = stringResource(R.string.places_action_try_again))
            }
        }
    }
}

@Composable
private fun PlacesNearbyOutageRow(outage: app.openhikes.core.model.PlaceSearchOutage) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            painter = painterResource(OpenHikesIcons.Warning),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = outageMessage(outage),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun PlacesNearbyInfoCard(title: String, message: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(PlaceCardCornerRadius),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(16.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
