package app.openhikes.feature.community

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.data.PhotoBitmapDecoder
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityListing
import app.openhikes.core.model.CuratedTrailFacts
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.WaymarkColor
import app.openhikes.core.ui.components.HikePhotoTileCornerRadius
import app.openhikes.core.ui.components.HikePhotoTileSize
import app.openhikes.core.ui.components.HikePhotoTileSpacing
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.rememberFocusReturn
import app.openhikes.core.ui.components.rememberPhotoStripState
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val PreviewCardCorner = 24.dp
private val PreviewTouchTarget = 48.dp
private val PreviewHeaderBadgeSize = 44.dp
private val PreviewHeaderIconSize = 22.dp
private val WaymarkDotSize = 12.dp
private val WaymarkBorderWidth = 1.dp
private val ToolbarSpinnerSize = 20.dp
private val ToolbarSpinnerStroke = 2.dp
private val ButtonSpinnerSize = 18.dp
private const val PHOTO_TILE_DECODE_PX = 320

@Composable
internal fun CommunityPreviewTopBar(
    title: String,
    showImportAction: Boolean,
    isSaved: Boolean,
    isImporting: Boolean,
    onBack: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
    weatherChip: @Composable () -> Unit = {}
) {
    SheetHeader(
        title = title,
        navigation = SheetHeaderNavigation.CLOSE,
        onNavigate = onBack,
        navigationTestTag = OpenHikesTestTags.COMMUNITY_PREVIEW_BACK,
        modifier = modifier
    ) {
        weatherChip()
        if (showImportAction) {
            IconButton(
                onClick = onImport,
                enabled = !isImporting,
                modifier = Modifier
                    .defaultMinSize(minWidth = PreviewTouchTarget, minHeight = PreviewTouchTarget)
                    .testTag(OpenHikesTestTags.COMMUNITY_IMPORT_TOOLBAR_BUTTON)
            ) {
                when {
                    isImporting -> CircularProgressIndicator(
                        strokeWidth = ToolbarSpinnerStroke,
                        modifier = Modifier.size(ToolbarSpinnerSize)
                    )
                    isSaved -> Icon(
                        painter = painterResource(OpenHikesIcons.CheckCircle),
                        contentDescription = stringResource(R.string.community_preview_open_in_my_hikes),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    else -> Icon(
                        painter = painterResource(OpenHikesIcons.Add),
                        contentDescription = stringResource(R.string.community_preview_add_to_my_hikes)
                    )
                }
            }
        }
    }
}

@Composable
internal fun CommunityPreviewHeader(listing: CommunityListing, modifier: Modifier = Modifier) {
    val routeTint = parseHexColorOrDefault(listing.tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(PreviewHeaderBadgeSize)
                .clip(CircleShape)
                .background(routeTint)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Hiking),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(PreviewHeaderIconSize)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = listing.title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.community_preview_credit),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun CommunityPreviewStatsCard(
    distanceMeters: Double,
    statistics: HikeRouteStatistics?,
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier
) {
    val rows = collectPreviewStatRows(distanceMeters, statistics, distanceUnit)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(PreviewCardCorner),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            rows.forEachIndexed { index, (label, value) ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp)
                        .semantics(mergeDescendants = true) {}
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        value,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun collectPreviewStatRows(
    distanceMeters: Double,
    statistics: HikeRouteStatistics?,
    distanceUnit: DistanceUnit
): List<Pair<String, String>> = buildList {
    add(
        stringResource(R.string.community_preview_stats_distance) to
            HikeMetricsFormatter.formatDistance(distanceMeters, distanceUnit)
    )
    statistics?.elevationGainMeters?.let {
        add(
            stringResource(R.string.community_preview_stats_gain) to
                HikeMetricsFormatter.formatElevation(it, distanceUnit)
        )
    }
    statistics?.elevationLossMeters?.let {
        add(
            stringResource(R.string.community_preview_stats_loss) to
                HikeMetricsFormatter.formatElevation(it, distanceUnit)
        )
    }
    statistics?.maxElevationMeters?.let {
        add(
            stringResource(R.string.community_preview_stats_high) to
                HikeMetricsFormatter.formatElevation(it, distanceUnit)
        )
    }
    statistics?.minElevationMeters?.let {
        add(
            stringResource(R.string.community_preview_stats_low) to
                HikeMetricsFormatter.formatElevation(it, distanceUnit)
        )
    }
}

/**
 * The strip of Commons photos along the trail. While they download, each of [pickedPhotoIds] has its
 * tile at its place along the walk from the start, a placeholder until its photo lands, so a landing
 * moves nothing and "Photo 2 of 12" holds. Once the search is over only the landed [photos] remain.
 */
@Composable
internal fun CommunityPreviewPhotosSection(
    photos: List<CommonsTrailPhoto>,
    pickedPhotoIds: List<String>,
    isSearching: Boolean,
    onOpenPhoto: (CommonsTrailPhoto) -> Unit,
    modifier: Modifier = Modifier
) {
    val tileIds = remember(photos, pickedPhotoIds) { pickedPhotoIds.ifEmpty { photos.map { it.id } } }
    if (!isSearching && tileIds.isEmpty()) return
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.community_preview_photos_heading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .semantics { heading() }
                .testTag(OpenHikesTestTags.COMMUNITY_PHOTOS_HEADING)
        )
        if (isSearching && tileIds.isEmpty()) {
            CommonsPhotosSearchingRow()
        } else {
            CommonsPhotoStrip(tileIds = tileIds, photos = photos, onOpenPhoto = onOpenPhoto)
        }
        if (photos.isNotEmpty()) {
            Text(
                text = stringResource(R.string.community_preview_commons_attribution),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OpenHikesTestTags.COMMUNITY_COMMONS_ATTRIBUTION)
            )
        }
    }
}

@Composable
private fun CommonsPhotoStrip(
    tileIds: List<String>,
    photos: List<CommonsTrailPhoto>,
    onOpenPhoto: (CommonsTrailPhoto) -> Unit
) {
    val landed = remember(photos) { photos.associateBy { it.id } }
    LazyRow(
        state = rememberPhotoStripState(tileIds),
        horizontalArrangement = Arrangement.spacedBy(HikePhotoTileSpacing),
        contentPadding = PaddingValues(0.dp)
    ) {
        itemsIndexed(items = tileIds, key = { _, id -> id }) { index, id ->
            val photo = landed[id]
            if (photo != null) {
                CommonsPhotoTile(
                    photo = photo,
                    index = index,
                    totalCount = tileIds.size,
                    onClick = { onOpenPhoto(photo) }
                )
            } else {
                CommonsPhotoPlaceholderTile()
            }
        }
    }
}

@Composable
private fun CommonsPhotosSearchingRow() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag(OpenHikesTestTags.COMMUNITY_COMMONS_SEARCHING)
    ) {
        CircularProgressIndicator(
            strokeWidth = ToolbarSpinnerStroke,
            modifier = Modifier.size(ButtonSpinnerSize)
        )
        Text(
            text = stringResource(R.string.community_preview_commons_searching),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CommonsPhotoTile(photo: CommonsTrailPhoto, index: Int, totalCount: Int, onClick: () -> Unit) {
    val focusReturn = rememberFocusReturn()
    val bitmap = rememberDecodedFileBitmap(photo.localFilePath, PHOTO_TILE_DECODE_PX)
    val tileDescription = stringResource(R.string.community_preview_photo_tile_cd, index + 1, totalCount)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(HikePhotoTileSize)
            .clip(RoundedCornerShape(HikePhotoTileCornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(focusReturn.modifier)
            .clickable {
                focusReturn.opening()
                onClick()
            }
            .semantics {
                role = Role.Button
                contentDescription = tileDescription
            }
            .testTag(OpenHikesTestTags.communityPhotoTile(index))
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
private fun CommonsPhotoPlaceholderTile() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(HikePhotoTileSize)
            .clip(RoundedCornerShape(HikePhotoTileCornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        CircularProgressIndicator(
            strokeWidth = ToolbarSpinnerStroke,
            modifier = Modifier.size(ButtonSpinnerSize)
        )
    }
}

@Composable
internal fun CommunityTrailFactsSection(
    facts: CuratedTrailFacts,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (facts.isEmpty) return
    val factRows = collectTrailFactRows(facts)
    val websiteUrl = facts.websiteUrl?.takeIf(String::isNotBlank)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.community_preview_facts_heading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(PreviewCardCorner),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(OpenHikesTestTags.COMMUNITY_TRAIL_FACTS)
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                factRows.forEachIndexed { index, (label, value, color) ->
                    FactRow(label = label, value = value, waymarkColor = color, showTopDivider = index > 0)
                }
                websiteUrl?.let { url ->
                    TrailWebsiteRow(url = url, showTopDivider = factRows.isNotEmpty(), onOpenUrl = onOpenUrl)
                }
            }
        }
    }
}

@Composable
private fun collectTrailFactRows(facts: CuratedTrailFacts): List<Triple<String, String, WaymarkColor?>> {
    val context = LocalContext.current
    return buildList {
        facts.waymark?.let { waymark ->
            CommunityFormatters.formatWaymark(context, waymark)?.let { label ->
                add(Triple(stringResource(R.string.community_preview_fact_waymark), label, waymark.color))
            }
        }
        facts.shape?.let {
            add(
                Triple(
                    stringResource(R.string.community_preview_fact_route),
                    CommunityFormatters.formatShape(context, it),
                    null
                )
            )
        }
        CommunityFormatters.formatBetween(context, facts)?.let {
            add(Triple(stringResource(R.string.community_preview_fact_between), it, null))
        }
        facts.via?.takeIf(String::isNotBlank)?.let {
            add(Triple(stringResource(R.string.community_preview_fact_via), it, null))
        }
        facts.operatorName?.takeIf(String::isNotBlank)?.let {
            add(Triple(stringResource(R.string.community_preview_fact_operator), it, null))
        }
    }
}

@Composable
private fun TrailWebsiteRow(url: String, showTopDivider: Boolean, onOpenUrl: (String) -> Unit) {
    if (showTopDivider) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = PreviewTouchTarget)
            .clickable { onOpenUrl(url) }
            .padding(vertical = 10.dp)
            .testTag(OpenHikesTestTags.COMMUNITY_TRAIL_WEBSITE)
    ) {
        Text(
            text = stringResource(R.string.community_preview_fact_website),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f)
        )
        Icon(
            painter = painterResource(OpenHikesIcons.OpenInNew),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun FactRow(label: String, value: String, waymarkColor: WaymarkColor? = null, showTopDivider: Boolean = false) {
    if (showTopDivider) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (waymarkColor != null) {
                val dotColor = parseHexColorOrDefault(waymarkColor.hex, MaterialTheme.colorScheme.primary)
                Surface(
                    color = dotColor,
                    shape = CircleShape,
                    border = BorderStroke(WaymarkBorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.size(WaymarkDotSize)
                ) {}
            }
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
internal fun rememberDecodedFileBitmap(filePath: String?, maxEdgePx: Int): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = filePath, key2 = maxEdgePx) {
        value = decodeFileBitmap(filePath, maxEdgePx)
    }
    return bitmap
}

/** Reads and decodes the picture at [filePath] off the main thread; null when there is none to show. */
@Suppress("InjectDispatcher")
internal suspend fun decodeFileBitmap(filePath: String?, maxEdgePx: Int): ImageBitmap? = if (filePath.isNullOrBlank()) {
    null
} else {
    withContext(Dispatchers.IO) {
        val bytes = runCatching { File(filePath).takeIf(File::isFile)?.readBytes() }.getOrNull()
        if (bytes != null && bytes.isNotEmpty()) {
            PhotoBitmapDecoder.decodeUprightBitmap(bytes, maxEdgePx)?.asImageBitmap()
        } else {
            null
        }
    }
}
