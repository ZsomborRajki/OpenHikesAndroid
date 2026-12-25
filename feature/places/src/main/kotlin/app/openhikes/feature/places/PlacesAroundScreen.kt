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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.TrailPlaceAroundEntry
import app.openhikes.core.model.TrailPlaceReach
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.ui.components.PlaceFilterSaveBanner
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.TrailPlaceKindChips
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private const val ITEMS_ABOVE_SECTIONS = 2

@Suppress("LongParameterList")
@Composable
fun PlacesAroundRoute(
    hikeId: HikeId,
    onBack: () -> Unit,
    onAddOwnPlace: (GeoCoordinate) -> Unit,
    modifier: Modifier = Modifier,
    onOpenPhoto: (String) -> Unit = {},
    isOnTop: Boolean = true,
    viewModel: PlacesAroundViewModel = hiltViewModel<PlacesAroundViewModel, PlacesAroundViewModel.Factory>(
        key = hikeId.value
    ) { factory ->
        factory.create(hikeId.value)
    },
    openShareSheet: (android.content.Context, PendingPlaceShare) -> Boolean = ::sharePlace
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(uiState.pendingLongPressCoordinate) {
        val coord = uiState.pendingLongPressCoordinate ?: return@LaunchedEffect
        viewModel.consumeLongPressCoordinate()
        onAddOwnPlace(coord)
    }

    LaunchedEffect(uiState.pendingShare) {
        if (uiState.pendingShare == null) return@LaunchedEffect
        val pending = viewModel.claimShare() ?: return@LaunchedEffect
        viewModel.onShareSheetResult(openShareSheet(context, pending))
    }

    PlacesAroundScreen(
        uiState = uiState,
        onBack = onBack,
        onSelectReach = viewModel::onSelectReach,
        onToggleSymbol = viewModel::onToggleSymbol,
        onRetryFilterSave = viewModel::onRetryFilterSave,
        onDismissFilterSaveError = viewModel::onDismissFilterSaveError,
        onRetrySearch = viewModel::onRetrySearch,
        onOpenPlace = viewModel::onSelectPlace,
        onAddPlace = viewModel::onAddPlace,
        onCloseCard = viewModel::onCloseCard,
        onShareCard = viewModel::onRequestShareCard,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        onDismissSaveRefusal = viewModel::onDismissSaveRefusal,
        onDismissShareFailure = viewModel::onDismissShareFailure,
        onTakeCardPhoto = {
            val place = uiState.selectedCard?.row?.place ?: return@PlacesAroundScreen
            viewModel.onTakeCardPhoto(place.id, place.coordinate)
        },
        onAddCardPhotos = {
            val place = uiState.selectedCard?.row?.place ?: return@PlacesAroundScreen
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
fun PlacesAroundScreen(
    uiState: PlacesAroundUiState,
    onBack: () -> Unit,
    onSelectReach: (TrailPlaceReach) -> Unit,
    onToggleSymbol: (TrailPlaceSymbol, Boolean) -> Unit,
    onRetrySearch: () -> Unit,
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
            .testTag(OpenHikesTestTags.PLACES_AROUND_SCREEN)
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
                PlacesAroundListContent(
                    uiState = uiState,
                    listReturn = listReturn,
                    onBack = onBack,
                    onSelectReach = onSelectReach,
                    onToggleSymbol = onToggleSymbol,
                    onRetryFilterSave = onRetryFilterSave,
                    onDismissFilterSaveError = onDismissFilterSaveError,
                    onRetrySearch = onRetrySearch,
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
private fun PlacesAroundListContent(
    uiState: PlacesAroundUiState,
    listReturn: PlaceListReturn,
    onBack: () -> Unit,
    onSelectReach: (TrailPlaceReach) -> Unit,
    onToggleSymbol: (TrailPlaceSymbol, Boolean) -> Unit,
    onRetryFilterSave: () -> Unit,
    onDismissFilterSaveError: () -> Unit,
    onRetrySearch: () -> Unit,
    onOpenPlace: (String) -> Unit,
    onAddPlace: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        SheetHeader(
            title = stringResource(R.string.places_screen_title_around),
            navigation = SheetHeaderNavigation.CLOSE,
            onNavigate = onBack,
            navigationTestTag = OpenHikesTestTags.PLACES_AROUND_BACK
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
            item(key = "filters") {
                PlacesAroundFiltersHeader(
                    shownSymbols = uiState.shownSymbols,
                    reach = uiState.reach,
                    distanceUnit = uiState.distanceUnit,
                    onToggleSymbol = onToggleSymbol,
                    onSelectReach = onSelectReach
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
            item(key = "status") { PlacesAroundStatusBlock(uiState = uiState, onRetry = onRetrySearch) }
            placesAroundListingSections(
                uiState = uiState,
                listReturn = listReturn,
                onOpenPlace = onOpenPlace,
                onAddPlace = onAddPlace
            )
            item(key = "footer") { PlacesAroundFooter() }
        }
    }
}

/**
 * The item of the list that holds the row of [rowKey], in the order [PlacesAroundListContent] draws
 * them: the filters, a filter that could not be saved, the status, and the sections.
 */
private fun PlacesAroundUiState.listItemOf(rowKey: String): Int? {
    val onTrailItem = if (failedFilterSymbols.isEmpty()) ITEMS_ABOVE_SECTIONS else ITEMS_ABOVE_SECTIONS + 1
    return when {
        listing.onTrail.any { it.rowKey == rowKey } -> onTrailItem
        listing.nearby.any { it.rowKey == rowKey } -> if (listing.onTrail.isEmpty()) onTrailItem else onTrailItem + 1
        else -> null
    }
}

private fun LazyListScope.placesAroundListingSections(
    uiState: PlacesAroundUiState,
    listReturn: PlaceListReturn,
    onOpenPlace: (String) -> Unit,
    onAddPlace: (String) -> Unit
) {
    if (uiState.listing.onTrail.isNotEmpty()) {
        item(key = "on_trail") {
            PlacesAroundSectionCard(
                title = stringResource(R.string.places_around_section_on_trail),
                entries = uiState.listing.onTrail,
                distanceUnit = uiState.distanceUnit,
                listReturn = listReturn,
                sectionTag = OpenHikesTestTags.PLACES_AROUND_ON_TRAIL,
                onOpenPlace = onOpenPlace,
                onAddPlace = onAddPlace
            )
        }
    }
    if (uiState.listing.nearby.isNotEmpty()) {
        item(key = "nearby") {
            PlacesAroundSectionCard(
                title = stringResource(R.string.places_around_section_nearby),
                entries = uiState.listing.nearby,
                distanceUnit = uiState.distanceUnit,
                listReturn = listReturn,
                sectionTag = OpenHikesTestTags.PLACES_AROUND_NEARBY,
                onOpenPlace = onOpenPlace,
                onAddPlace = onAddPlace
            )
        }
    }
}

@Composable
private fun PlacesAroundFooter() {
    Text(
        text = stringResource(R.string.places_around_footer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun PlacesAroundFiltersHeader(
    shownSymbols: Set<TrailPlaceSymbol>,
    reach: TrailPlaceReach,
    distanceUnit: DistanceUnit,
    onToggleSymbol: (TrailPlaceSymbol, Boolean) -> Unit,
    onSelectReach: (TrailPlaceReach) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TrailPlaceKindChips(shownSymbols = shownSymbols, onToggleSymbol = onToggleSymbol)
        PlacesReachSelector(selected = reach, distanceUnit = distanceUnit, onSelect = onSelectReach)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PlacesReachSelector(
    selected: TrailPlaceReach,
    distanceUnit: DistanceUnit,
    onSelect: (TrailPlaceReach) -> Unit
) {
    val options = listOf(TrailPlaceReach.ON_TRAIL, TrailPlaceReach.NEARBY, TrailPlaceReach.AROUND)
    Row(
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.PLACES_AROUND_REACH)
    ) {
        options.forEachIndexed { index, reach ->
            val shape = when (index) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            val label = when (reach) {
                TrailPlaceReach.ON_TRAIL -> stringResource(R.string.places_around_reach_on_trail)
                TrailPlaceReach.NEARBY,
                TrailPlaceReach.AROUND -> HikeMetricsFormatter.formatDistance(reach.meters, distanceUnit)
            }
            ToggleButton(
                checked = selected == reach,
                onCheckedChange = { if (it) onSelect(reach) },
                shapes = shape,
                modifier = Modifier
                    .weight(1f)
                    .testTag(OpenHikesTestTags.placesAroundReachOption(reach.name.lowercase()))
            ) {
                Text(text = label, maxLines = 1)
            }
        }
    }
}

@Composable
private fun PlacesAroundStatusBlock(uiState: PlacesAroundUiState, onRetry: () -> Unit) {
    when (uiState.phase) {
        PlacesAroundPhase.SEARCHING -> PlacesAroundSearchingRow()
        PlacesAroundPhase.FAILED -> PlacesAroundFailedCard(outage = uiState.outage, onRetry = onRetry)
        PlacesAroundPhase.FOUND -> {
            uiState.outage?.let { PlacesAroundOutageInlineRow(outage = it) }
            if (uiState.listing.isEmpty) {
                PlacesAroundEmptyCard()
            }
        }
    }
}

@Composable
private fun PlacesAroundSearchingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.PLACES_AROUND_SEARCHING)
    ) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(
            text = stringResource(R.string.places_around_searching),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PlacesAroundFailedCard(outage: app.openhikes.core.model.PlaceSearchOutage?, onRetry: () -> Unit) {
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
            if (outage != null) {
                Text(
                    text = outageMessage(outage),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            Button(onClick = onRetry) {
                Text(text = stringResource(R.string.places_action_try_again))
            }
        }
    }
}

@Composable
private fun PlacesAroundOutageInlineRow(outage: app.openhikes.core.model.PlaceSearchOutage) {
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
private fun PlacesAroundEmptyCard() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(PlaceCardCornerRadius),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.places_around_empty_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(R.string.places_around_empty_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PlacesAroundSectionCard(
    title: String,
    entries: List<TrailPlaceAroundEntry>,
    distanceUnit: DistanceUnit,
    listReturn: PlaceListReturn,
    sectionTag: String,
    onOpenPlace: (String) -> Unit,
    onAddPlace: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(PlaceCardCornerRadius),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(sectionTag)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                entries.forEachIndexed { index, entry ->
                    key(entry.rowKey) {
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        TrailPlaceAroundListRow(
                            entry = entry,
                            distanceUnit = distanceUnit,
                            listReturn = listReturn,
                            onOpen = { onOpenPlace(entry.id) },
                            onAdd = { onAddPlace(entry.id) }
                        )
                    }
                }
            }
        }
    }
}
