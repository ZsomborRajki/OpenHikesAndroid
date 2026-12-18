package app.openhikes.feature.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.components.ElevationProfileChart
import app.openhikes.core.ui.components.TrailDifficultySection
import app.openhikes.core.ui.components.TrailSurfaceSection
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.PublishedHikeTestTags

private val ScreenHorizontalPadding = 16.dp
private val SectionSpacing = 16.dp
private val StateCardCorner = 24.dp
private val MinButtonHeight = 48.dp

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
    viewModel: CommunityTrailPreviewViewModel =
        hiltViewModel<CommunityTrailPreviewViewModel, CommunityTrailPreviewViewModel.Factory>(
            key = "community-preview-$listingId"
        ) { factory -> factory.create(listingId) }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var unsentReport by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(uiState.pendingOpenHikeId) {
        val hikeId = uiState.pendingOpenHikeId ?: return@LaunchedEffect
        viewModel.onConsumePendingOpenHike()
        onOpenSavedHike(hikeId)
    }
    LaunchedEffect(uiState.pendingOpenPhotoId) {
        val photoId = uiState.pendingOpenPhotoId ?: return@LaunchedEffect
        viewModel.onConsumePendingOpenPhoto()
        onOpenPhoto(listingId, photoId)
    }
    LaunchedEffect(uiState.isClosing) {
        if (!uiState.isClosing) return@LaunchedEffect
        viewModel.onConsumeClosing()
        onBack()
    }
    unsentReport?.let { text ->
        CommunityReportFallbackDialog(reportText = text, onDismiss = { unsentReport = null })
    }

    CommunityTrailPreviewScreen(
        uiState = uiState,
        scrubDistanceProvider = { viewModel.scrubDistanceMeters.value },
        onBack = onBack,
        onRetry = viewModel::onRetry,
        onScrubDistance = viewModel::onScrubDistance,
        onImport = viewModel::onImport,
        onRetryFailedPhotos = viewModel::onRetryFailedPhotos,
        onOpenPhoto = { photo -> onOpenPhoto(listingId, photo.id) },
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        onReport = {
            viewModel.report()?.let { report ->
                if (!openCommunityReport(context, report)) unsentReport = report.plainText
            }
        },
        onBlock = viewModel::onBlockAuthor,
        modifier = modifier
    )
}

/**
 * Stateless Material 3 Expressive community trail preview screen used by the app and screenshot
 * tests: a curated route, or a hike another hiker published, which also offers Report and Block.
 */
@Suppress("LongParameterList")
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
    onReport: () -> Unit = {},
    onBlock: () -> Unit = {}
) {
    val listing = uiState.listing
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN)
    ) {
        CommunityPreviewTopBar(
            title = listing?.title ?: stringResource(R.string.community_section_default_title),
            showImportAction = uiState.phase == CommunityPreviewPhase.LOADED && listing != null,
            isSaved = uiState.isSaved,
            isImporting = uiState.isImporting,
            onBack = onBack,
            onImport = onImport,
            moderation = moderationMenu(uiState, onReport = onReport, onBlock = onBlock)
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
                CommunityPreviewPhase.FAILED -> CommunityPreviewFailureCard(onRetry = onRetry)
                CommunityPreviewPhase.GONE -> CommunityPreviewGoneCard()
                CommunityPreviewPhase.LOADED -> if (listing != null) {
                    CommunityPreviewLoadedSections(
                        uiState = uiState,
                        onImport = onImport,
                        onRetryFailedPhotos = onRetryFailedPhotos,
                        onOpenPhoto = onOpenPhoto,
                        onOpenUrl = onOpenUrl
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/** The More menu with Report and Block, for a hike another hiker published that is still listed. */
private fun moderationMenu(
    uiState: CommunityTrailPreviewUiState,
    onReport: () -> Unit,
    onBlock: () -> Unit
): (@Composable () -> Unit)? {
    val listing = uiState.listing?.takeIf { uiState.canReportAndBlock } ?: return null
    return {
        CommunityModerationMenu(
            reportLabel = stringResource(R.string.community_report_hike),
            authorName = listing.publication?.authorName.orEmpty(),
            blockMessage = stringResource(R.string.community_block_hike_message),
            onReport = onReport,
            onBlock = onBlock
        )
    }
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
    onOpenUrl: (String) -> Unit
) {
    val listing = uiState.listing ?: return
    CommunityPreviewStatsCard(
        distanceMeters = listing.distanceMeters,
        statistics = uiState.statistics,
        distanceUnit = uiState.distanceUnit
    )
    CommunityPreviewPhotosSection(
        photos = uiState.photos,
        placeholderCount = uiState.photoPlaceholderCount,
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
        onImport = onImport,
        onRetryFailedPhotos = onRetryFailedPhotos
    )
    if (listing.isCurated) {
        CommunityOsmAttributionFooter(
            osmRelationUrl = listing.osmRelationUrl,
            onOpenUrl = onOpenUrl
        )
    }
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
private fun CommunityPreviewFailureCard(onRetry: () -> Unit) {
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
                text = stringResource(R.string.community_preview_failure_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.community_preview_failure_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            FilledTonalButton(
                onClick = onRetry,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .defaultMinSize(minHeight = MinButtonHeight)
                    .testTag(OpenHikesTestTags.COMMUNITY_TRY_AGAIN)
            ) {
                Text(text = stringResource(R.string.community_try_again))
            }
        }
    }
}

/** A published hike taken down, unpublished or deleted since the list was fetched. */
@Composable
private fun CommunityPreviewGoneCard() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(StateCardCorner),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(PublishedHikeTestTags.COMMUNITY_HIKE_GONE)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.CloudOff),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.community_preview_gone_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.community_preview_gone_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}
