package app.openhikes.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.ui.components.ElevationProfileChart
import app.openhikes.core.ui.components.TrailDifficultySection
import app.openhikes.core.ui.components.TrailSurfaceSection
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ScreenHorizontalPadding = 16.dp
private val SectionSpacing = 16.dp
private val StateCardCorner = 24.dp

/**
 * Stateful Navigation 3 entry composable for [CommunityTrailPreviewRoute].
 */
@Composable
fun CommunityTrailPreviewRoute(
    listingId: String,
    onBack: () -> Unit,
    onOpenSavedHike: (HikeId) -> Unit,
    onOpenPhoto: (ownerKey: String, photoId: String) -> Unit,
    modifier: Modifier = Modifier,
    weatherChip: @Composable (about: WeatherSubject) -> Unit = {},
    viewModel: CommunityTrailPreviewViewModel =
        hiltViewModel<CommunityTrailPreviewViewModel, CommunityTrailPreviewViewModel.Factory>(
            key = "community-preview-$listingId"
        ) { factory -> factory.create(listingId) }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrubDistanceState = viewModel.scrubDistanceMeters.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(uiState.pendingOpenHikeId) {
        val hikeId = uiState.pendingOpenHikeId ?: return@LaunchedEffect
        if (viewModel.onOpeningSavedHike()) onOpenSavedHike(hikeId)
    }
    LaunchedEffect(uiState.pendingOpenPhotoId) {
        val photoId = uiState.pendingOpenPhotoId ?: return@LaunchedEffect
        viewModel.onConsumePendingOpenPhoto()
        onOpenPhoto(listingId, photoId)
    }

    CommunityTrailPreviewScreen(
        uiState = uiState,
        scrubDistanceProvider = { scrubDistanceState.value },
        onBack = onBack,
        onRetry = viewModel::onRetry,
        onScrubDistance = viewModel::onScrubDistance,
        onImport = viewModel::onImport,
        onRetryFailedPhotos = viewModel::onRetryFailedPhotos,
        onOpenPhoto = { photo -> onOpenPhoto(listingId, photo.id) },
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        modifier = modifier,
        onSaveResultSeen = viewModel::onSaveResultSeen,
        weatherChip = weatherChip
    )
}

/**
 * Stateless Material 3 Expressive curated trail preview screen used by the app and screenshot tests.
 */
@Composable
fun CommunityTrailPreviewScreen(
    uiState: CommunityTrailPreviewUiState,
    scrubDistanceProvider: () -> Double,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onScrubDistance: (Double) -> Unit,
    onImport: () -> Unit,
    onRetryFailedPhotos: () -> Unit,
    onOpenPhoto: (CommonsTrailPhoto) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    onSaveResultSeen: () -> Unit = {},
    weatherChip: @Composable (about: WeatherSubject) -> Unit = {}
) {
    val listing = uiState.listing
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN)
    ) {
        CommunityPreviewTopBar(
            title = listing?.title ?: stringResource(R.string.community_section_default_title),
            showImportAction = uiState.offersImport(),
            isSaved = uiState.isSaved,
            isImporting = uiState.isImporting,
            onBack = onBack,
            onImport = onImport,
            weatherChip = { uiState.weatherPlace()?.let { weatherChip(it) } }
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(SectionSpacing),
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenHorizontalPadding, vertical = 8.dp)
        ) {
            if (uiState.hasElevationChart && uiState.profile != null && listing != null) {
                CommunityPreviewElevationSection(
                    profile = uiState.profile,
                    distanceUnit = uiState.distanceUnit,
                    tintHex = listing.tintHex,
                    hasFilledElevation = uiState.hasFilledElevation,
                    scrubDistanceProvider = scrubDistanceProvider,
                    onScrubDistance = onScrubDistance
                )
            }
            if (listing != null) {
                CommunityPreviewHeader(listing = listing)
            }
            when (uiState.phase) {
                CommunityPreviewPhase.LOADING -> CommunityPreviewLoadingCard()
                CommunityPreviewPhase.FAILED -> CommunityPreviewFailureCard(
                    outage = uiState.failureOutage,
                    onRetry = onRetry
                )
                CommunityPreviewPhase.LOADED -> if (listing != null) {
                    CommunityPreviewLoadedSections(
                        uiState = uiState,
                        onImport = onImport,
                        onRetryFailedPhotos = onRetryFailedPhotos,
                        onOpenPhoto = onOpenPhoto,
                        onOpenUrl = onOpenUrl,
                        onSaveResultSeen = onSaveResultSeen
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/** Whether there is a trail to save, and a library this launch could open to save it in. */
private fun CommunityTrailPreviewUiState.offersImport(): Boolean =
    phase == CommunityPreviewPhase.LOADED && listing != null && route.size >= 2 && !isLibraryUnavailable

/** The midpoint of the trail's route, which the shell asks the weather for while the trail is previewed. */
private fun CommunityTrailPreviewUiState.weatherPlace(): WeatherSubject.Place? {
    val title = listing?.title ?: return null
    return route.getOrNull(route.size / 2)?.let { WeatherSubject.Place(it.coordinate, title) }
}

@Composable
private fun CommunityPreviewElevationSection(
    profile: app.openhikes.core.model.RouteProfile,
    distanceUnit: app.openhikes.core.model.DistanceUnit,
    tintHex: String,
    hasFilledElevation: Boolean,
    scrubDistanceProvider: () -> Double,
    onScrubDistance: (Double) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ElevationProfileChart(
            profile = profile,
            distanceUnit = distanceUnit,
            tintHex = tintHex,
            scrubDistanceProvider = scrubDistanceProvider,
            onScrubDistance = onScrubDistance
        )
        if (hasFilledElevation) {
            Text(
                text = stringResource(
                    R.string.community_preview_elevation_credit,
                    ElevationCredit.SOURCE_NAME
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OpenHikesTestTags.COMMUNITY_ELEVATION_ATTRIBUTION)
            )
        }
    }
}

@Composable
private fun CommunityPreviewLoadedSections(
    uiState: CommunityTrailPreviewUiState,
    onImport: () -> Unit,
    onRetryFailedPhotos: () -> Unit,
    onOpenPhoto: (CommonsTrailPhoto) -> Unit,
    onOpenUrl: (String) -> Unit,
    onSaveResultSeen: () -> Unit
) {
    val listing = uiState.listing ?: return
    CommunityPreviewStatsCard(
        distanceMeters = listing.distanceMeters,
        statistics = uiState.statistics,
        distanceUnit = uiState.distanceUnit
    )
    CommunityPreviewPhotosSection(
        photos = uiState.photos,
        pickedPhotoIds = uiState.pickedPhotoIds,
        isSearching = uiState.isSearchingPhotos,
        onOpenPhoto = onOpenPhoto
    )
    if (!listing.facts.isEmpty) {
        CommunityTrailFactsSection(
            facts = listing.facts,
            onOpenUrl = onOpenUrl
        )
    }
    uiState.surfaceBreakdown?.let { breakdown ->
        TrailSurfaceSection(breakdown = breakdown, distanceUnit = uiState.distanceUnit)
    }
    uiState.difficultyBreakdown?.let { breakdown ->
        TrailDifficultySection(breakdown = breakdown, distanceUnit = uiState.distanceUnit)
    }
    listing.notes?.takeIf(String::isNotBlank)?.let { description ->
        CommunityPreviewNotesCard(description = description)
    }
    CommunityPreviewImportSection(
        isSaved = uiState.isSaved,
        isImporting = uiState.isImporting,
        importError = uiState.importError,
        failedPhotoCount = uiState.missingPhotoCount,
        isRetryingPhotos = uiState.isRetryingPhotos,
        photoRetryFailed = uiState.photoRetryFailed,
        onImport = onImport,
        onRetryFailedPhotos = onRetryFailedPhotos,
        onSaveResultSeen = onSaveResultSeen,
        isLibraryUnavailable = uiState.isLibraryUnavailable
    )
    CommunityOsmAttributionFooter(
        osmRelationUrl = listing.osmRelationUrl,
        onOpenUrl = onOpenUrl
    )
}

@Composable
private fun CommunityPreviewNotesCard(description: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.community_preview_details_heading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(StateCardCorner),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.community_preview_description_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun CommunityPreviewLoadingCard() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(StateCardCorner),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.COMMUNITY_HIKE_LOADING)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            CircularProgressIndicator()
            Text(
                text = stringResource(R.string.community_preview_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CommunityPreviewFailureCard(outage: CuratedTrailOutage?, onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(StateCardCorner),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.COMMUNITY_HIKE_FAILURE)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Warning),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
            Text(
                text = stringResource(
                    when (outage) {
                        CuratedTrailOutage.OFFLINE -> R.string.community_outage_offline_title
                        CuratedTrailOutage.DATA_SAVER -> R.string.community_outage_data_saver_title
                        CuratedTrailOutage.RATE_LIMITED -> R.string.community_outage_rate_limited_title
                        CuratedTrailOutage.UNAVAILABLE, null -> R.string.community_preview_failure_title
                    }
                ),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(
                    when (outage) {
                        CuratedTrailOutage.OFFLINE -> R.string.community_outage_offline_suggestion
                        CuratedTrailOutage.DATA_SAVER -> R.string.community_outage_data_saver_suggestion
                        CuratedTrailOutage.RATE_LIMITED -> R.string.community_preview_rate_limited_body
                        CuratedTrailOutage.UNAVAILABLE, null -> R.string.community_preview_failure_body
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            FilledTonalButton(
                onClick = onRetry,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .testTag(OpenHikesTestTags.COMMUNITY_TRY_AGAIN)
            ) {
                Text(text = stringResource(R.string.community_try_again))
            }
        }
    }
}
