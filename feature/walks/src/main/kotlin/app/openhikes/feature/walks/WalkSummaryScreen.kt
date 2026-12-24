package app.openhikes.feature.walks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.ui.components.LibraryUnavailableBody
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.format.rememberIs24HourClock
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.ZoneId

private val HorizontalPadding = 16.dp
private val SectionSpacing = 20.dp

/**
 * Stateful hike summary destination scoped to a saved [walkId] on [hikeId].
 *
 * [onOpenPhoto] opens the hike's photo viewer at a photo id, and [onFindPhotos] the hike's
 * *Find Photos of This Hike* search.
 */
@Composable
fun WalkSummaryRoute(
    hikeId: HikeId,
    walkId: String,
    onBack: () -> Unit,
    onCollapseSheet: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenPhoto: (String) -> Unit = {},
    onFindPhotos: () -> Unit = {},
    viewModel: WalkSummaryViewModel = hiltViewModel<WalkSummaryViewModel, WalkSummaryViewModel.Factory>(
        key = "${hikeId.value}-$walkId"
    ) { factory ->
        factory.create(rawHikeId = hikeId.value, walkId = walkId)
    }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrubDistanceState = viewModel.scrubDistanceMeters.collectAsStateWithLifecycle()

    WalkSummaryScreen(
        uiState = uiState,
        onBack = onBack,
        onShowOnMap = { viewModel.onShowOnMap(onCollapseSheet) },
        onShare = onShare,
        modifier = modifier,
        scrubDistanceProvider = { scrubDistanceState.value },
        onScrubDistance = viewModel::onScrubDistance,
        onOpenPhoto = onOpenPhoto,
        onFindPhotos = onFindPhotos,
        loadPhotoThumbnailBytes = viewModel::loadPhotoThumbnailBytes
    )
}

/**
 * Stateless hike summary screen shared across runtime, tests, previews, and screenshot tests.
 *
 * Laid out as the hike's own screen is: the trail's profile with the stretches the walk covered,
 * the walk's own figures, the day as the heading, a Details card, and the hike's photos. *Show on
 * Map* and *Share* are in the header. [scrubDistanceProvider] is read only by the chart's leaves.
 */
@Composable
fun WalkSummaryScreen(
    uiState: WalkSummaryUiState,
    onBack: () -> Unit,
    onShowOnMap: () -> Unit,
    modifier: Modifier = Modifier,
    onShare: () -> Unit = {},
    scrubDistanceProvider: () -> Double = { 0.0 },
    onScrubDistance: (Double) -> Unit = {},
    onOpenPhoto: (String) -> Unit = {},
    onFindPhotos: () -> Unit = {},
    loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray? = { null },
    zoneId: ZoneId = ZoneId.systemDefault(),
    is24Hour: Boolean = rememberIs24HourClock()
) {
    val walk = uiState.walk

    Column(modifier = modifier.fillMaxSize()) {
        WalkSummaryTopBar(
            canShowOnMap = uiState.canShowOnMap,
            canShare = uiState.canShare,
            onBack = onBack,
            onShowOnMap = onShowOnMap,
            onShare = onShare
        )
        if (walk == null && uiState.isLoaded) {
            if (uiState.isLibraryUnavailable) {
                LibraryUnavailableBody(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(HorizontalPadding)
                )
            } else {
                MissingWalkState(modifier = Modifier.weight(1f))
            }
        } else if (walk != null) {
            WalkSummaryList(
                uiState = uiState,
                walk = walk,
                zoneId = zoneId,
                is24Hour = is24Hour,
                callbacks = WalkSummaryListCallbacks(
                    scrubDistanceProvider = scrubDistanceProvider,
                    onScrubDistance = onScrubDistance,
                    onOpenPhoto = onOpenPhoto,
                    onFindPhotos = onFindPhotos,
                    loadPhotoThumbnailBytes = loadPhotoThumbnailBytes
                ),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/**
 * The shared sheet header, with *Show on Map* — the screen's call to action, filled — and *Share*
 * beside Close. *Show on Map* is off where there are no stretches to show: a walk that covered
 * nothing, and a trail that has changed since, which the line under the graph explains.
 */
@Composable
private fun WalkSummaryTopBar(
    canShowOnMap: Boolean,
    canShare: Boolean,
    onBack: () -> Unit,
    onShowOnMap: () -> Unit,
    onShare: () -> Unit
) {
    SheetHeader(
        title = stringResource(R.string.walk_summary_title),
        navigation = SheetHeaderNavigation.CLOSE,
        onNavigate = onBack,
        navigationTestTag = OpenHikesTestTags.WALK_SUMMARY_BACK
    ) {
        FilledIconButton(
            onClick = onShowOnMap,
            enabled = canShowOnMap,
            modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHOW_ON_MAP)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Map),
                contentDescription = stringResource(R.string.walk_summary_show_on_map)
            )
        }
        IconButton(
            onClick = onShare,
            enabled = canShare,
            modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Share),
                contentDescription = stringResource(R.string.walk_summary_share_description)
            )
        }
    }
}

private class WalkSummaryListCallbacks(
    val scrubDistanceProvider: () -> Double,
    val onScrubDistance: (Double) -> Unit,
    val onOpenPhoto: (String) -> Unit,
    val onFindPhotos: () -> Unit,
    val loadPhotoThumbnailBytes: suspend (HikePhoto) -> ByteArray?
)

@Composable
private fun WalkSummaryList(
    uiState: WalkSummaryUiState,
    walk: HikeWalk,
    zoneId: ZoneId,
    is24Hour: Boolean,
    callbacks: WalkSummaryListCallbacks,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.WALK_SUMMARY_SCREEN),
        contentPadding = PaddingValues(
            start = HorizontalPadding,
            top = 4.dp,
            end = HorizontalPadding,
            bottom = SectionSpacing
        ),
        verticalArrangement = Arrangement.spacedBy(SectionSpacing)
    ) {
        item(key = "coverage") {
            WalkSummaryCoverageSection(
                uiState = uiState,
                walk = walk,
                scrubDistanceProvider = callbacks.scrubDistanceProvider,
                onScrubDistance = callbacks.onScrubDistance
            )
        }
        uiState.figures?.let { figures ->
            item(key = "figures") {
                WalkFigureStrip(figures = figures, distanceUnit = uiState.distanceUnit)
            }
        }
        item(key = "day") {
            WalkDayHeader(
                walk = walk,
                hikeTitle = uiState.hikeTitle,
                tintHex = uiState.tintHex,
                hasHike = uiState.hasHike,
                zoneId = zoneId,
                is24Hour = is24Hour
            )
        }
        item(key = "details") {
            WalkDetailsCard(
                walk = walk,
                trailAscentMeters = uiState.trailAscentMeters,
                distanceUnit = uiState.distanceUnit,
                zoneId = zoneId,
                is24Hour = is24Hour
            )
        }
        if (uiState.hasHike) {
            item(key = "photos") {
                WalkSummaryPhotosSection(
                    photos = uiState.photos,
                    loadThumbnailBytes = callbacks.loadPhotoThumbnailBytes,
                    onOpenPhoto = callbacks.onOpenPhoto,
                    onFindPhotos = callbacks.onFindPhotos
                )
            }
        }
    }
}

@Composable
private fun MissingWalkState(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(HorizontalPadding)
    ) {
        Text(
            text = stringResource(R.string.walk_summary_not_found),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
