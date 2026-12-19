package app.openhikes.feature.walks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.ui.components.ElevationProfileChart
import app.openhikes.core.ui.components.HikePhotoStrip
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.uppercaseForLabel
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import java.time.ZoneId

private val CardCornerRadius = 24.dp
private val CardPadding = 16.dp
private val RowHorizontalPadding = 16.dp
private val RowMinHeight = 52.dp
private val ProgressBarHeight = 10.dp
private val HeaderDotSize = 10.dp
private val PhotoRowIconSize = 20.dp
private const val ACCESSIBILITY_FONT_SCALE_THRESHOLD = 1.5f
private const val MINIMUM_UNCOVERED_DISPLAY_METERS = 1.0

/** The walk's own figures, in the share card's order: each left out where there is nothing true. */
private val SummaryFigures = WalkShareStat.defaultShown

/**
 * What the summary leads with: how much of the trail the walk covered, how it ended, and which of
 * the trail it was — the trail's profile with the covered stretches in the hike's colour, or the bar
 * for a trail with no heights and a walk whose hike has gone.
 *
 * The chart reads the tracker through [scrubDistanceProvider] in its own leaves, so a scrub never
 * recomposes this section.
 */
@Composable
internal fun WalkSummaryCoverageSection(
    uiState: WalkSummaryUiState,
    walk: HikeWalk,
    scrubDistanceProvider: () -> Double,
    onScrubDistance: (Double) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WalkCompletionLine(walk = walk, distanceUnit = uiState.distanceUnit)
        when (val graph = uiState.graph) {
            is WalkSummaryGraph.Profile -> ElevationProfileChart(
                profile = graph.profile,
                distanceUnit = uiState.distanceUnit,
                tintHex = uiState.tintHex,
                scrubDistanceProvider = scrubDistanceProvider,
                onScrubDistance = onScrubDistance,
                coverage = graph.coverage
            )
            WalkSummaryGraph.Bar -> WalkCompletionBar(walk = walk, tintHex = uiState.tintHex)
        }
        if (uiState.isRouteChanged) {
            Text(
                text = stringResource(R.string.walk_summary_trail_changed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OpenHikesTestTags.WALK_TRAIL_CHANGED)
            )
        }
    }
}

/**
 * The share of the trail covered, how the walk ended, and what it left: one element, spoken as
 * "62 percent complete, 3.5 km remaining". What was left stands beside the figure where the two fit
 * one line, and under it where they do not.
 */
@Composable
private fun WalkCompletionLine(walk: HikeWalk, distanceUnit: DistanceUnit) {
    val percent = HikeMetricsFormatter.wholePercent(walk.coveredFraction)
    val uncovered = walk.uncoveredMeters.takeIf { it >= MINIMUM_UNCOVERED_DISPLAY_METERS }
    val spoken = if (uncovered != null) {
        pluralStringResource(
            R.plurals.walk_summary_completion_remaining_description,
            percent,
            percent,
            HikeMetricsFormatter.formatSpokenDistance(uncovered, distanceUnit)
        )
    } else {
        pluralStringResource(R.plurals.walk_summary_completion_description, percent, percent)
    }
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.WALK_COMPLETION)
            .clearAndSetSemantics { contentDescription = spoken }
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .alignByBaseline()
                .padding(end = 12.dp)
        ) {
            Text(
                text = HikeMetricsFormatter.formatPercent(walk.coveredFraction),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.alignByBaseline()
            )
            Text(
                text = endReasonLabel(walk.endReason),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline()
            )
        }
        if (uncovered != null) {
            Text(
                text = stringResource(
                    R.string.walk_summary_uncovered,
                    HikeMetricsFormatter.formatDistance(uncovered, distanceUnit)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline()
            )
        }
    }
}

@Composable
@ReadOnlyComposable
private fun endReasonLabel(reason: TrailWalkEndReason): String = stringResource(
    when (reason) {
        TrailWalkEndReason.REACHED_END -> R.string.walk_summary_reason_reached_end
        TrailWalkEndReason.ABANDONED -> R.string.walk_summary_reason_abandoned
        TrailWalkEndReason.RECORDED -> R.string.walk_summary_reason_recorded
        TrailWalkEndReason.ROUTE_CHANGED -> R.string.walk_summary_reason_route_changed
        TrailWalkEndReason.ENDED -> R.string.walk_summary_reason_ended
    }
)

/** The share of the trail covered, as a bar. Silent: the line over it speaks the same share. */
@Composable
private fun WalkCompletionBar(walk: HikeWalk, tintHex: String) {
    val accent = parseHexColorOrDefault(tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val fraction = walk.coveredFraction.toFloat().coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { fraction },
        color = accent,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        drawStopIndicator = {},
        gapSize = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(ProgressBarHeight)
            .clip(CircleShape)
            .clearAndSetSemantics {}
    )
}

/**
 * The walk's own figures — the four its share card prints, in the card's order — side by side, or
 * two by two at large text sizes so no value is cut short.
 */
@Composable
internal fun WalkFigureStrip(figures: WalkShareFigures, distanceUnit: DistanceUnit, modifier: Modifier = Modifier) {
    val printed = WalkShareFormatting.printedRows(figures, SummaryFigures, distanceUnit)
    if (printed.isEmpty()) return
    val isLargeFont = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE_THRESHOLD
    val rows = if (isLargeFont) printed.chunked(2) else listOf(printed)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(CardPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    row.forEach { (stat, value) ->
                        WalkFigure(stat = stat, value = value, modifier = Modifier.weight(1f))
                    }
                    // A short last row keeps its cells the width of the ones above.
                    repeat((rows.first().size - row.size).coerceAtLeast(0)) {
                        Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun WalkFigure(stat: WalkShareStat, value: String, modifier: Modifier = Modifier) {
    val caption = stringResource(WalkShareFormatting.captionRes(stat))
    val spoken = "${stringResource(WalkShareFormatting.fullNameRes(stat))}, $value"
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken }
    ) {
        Text(
            text = caption.uppercaseForLabel(LocalConfiguration.current.locales[0]),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * The day the walk was walked on, as the heading the hike's own screen gives its name, with its
 * hours and its trail under it.
 */
@Composable
internal fun WalkDayHeader(
    walk: HikeWalk,
    hikeTitle: String,
    tintHex: String,
    hasHike: Boolean,
    zoneId: ZoneId,
    is24Hour: Boolean,
    modifier: Modifier = Modifier
) {
    val locale = LocalConfiguration.current.locales[0]
    val hours = WalkSummaryWords.hours(walk.startedAtEpochMillis, walk.endedAtEpochMillis, locale, zoneId, is24Hour)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = WalkSummaryWords.day(walk.startedAtEpochMillis, locale, zoneId),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.semantics(mergeDescendants = true) {}
        ) {
            if (hasHike) {
                Box(
                    modifier = Modifier
                        .size(HeaderDotSize)
                        .background(
                            color = parseHexColorOrDefault(tintHex, MaterialTheme.colorScheme.primary).toOpaque(),
                            shape = CircleShape
                        )
                )
            }
            Text(
                text = if (hasHike && hikeTitle.isNotEmpty()) "$hours · $hikeTitle" else hours,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * When the walk began and ended, how far along the trail it got, and the trail's own length and
 * climb to read the walk's against.
 */
@Composable
internal fun WalkDetailsCard(
    walk: HikeWalk,
    trailAscentMeters: Double?,
    distanceUnit: DistanceUnit,
    zoneId: ZoneId,
    is24Hour: Boolean,
    modifier: Modifier = Modifier
) {
    val locale = LocalConfiguration.current.locales[0]
    val rows = buildList {
        add(
            stringResource(R.string.walk_summary_stat_started) to
                timestamp(walk.startedAtEpochMillis, locale, zoneId, is24Hour)
        )
        add(
            stringResource(R.string.walk_summary_stat_ended) to
                timestamp(walk.endedAtEpochMillis, locale, zoneId, is24Hour)
        )
        add(
            stringResource(R.string.walk_summary_stat_furthest_point) to
                HikeMetricsFormatter.formatDistance(walk.furthestDistanceMeters, distanceUnit)
        )
        add(
            stringResource(R.string.walk_summary_stat_trail_distance) to
                HikeMetricsFormatter.formatDistance(walk.routeDistanceMeters, distanceUnit)
        )
        if (trailAscentMeters != null && trailAscentMeters > 0.0) {
            add(
                stringResource(R.string.walk_summary_stat_trail_ascent) to
                    HikeMetricsFormatter.formatElevation(trailAscentMeters, distanceUnit)
            )
        }
    }
    SummarySectionCard(title = stringResource(R.string.walk_summary_section_details), modifier = modifier) {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) SummaryDivider()
            WalkDetailRow(label = label, value = value)
        }
    }
}

private fun timestamp(epochMillis: Long, locale: java.util.Locale, zoneId: ZoneId, is24Hour: Boolean): String =
    HikeMetricsFormatter.formatDateTime(epochMillis, locale = locale, zoneId = zoneId, is24Hour = is24Hour)

@Composable
private fun WalkDetailRow(label: String, value: String) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(end = 8.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * The hike's photos, in the section the hike's own screen draws them in: the strip when there are
 * any, and *Find Photos of This Hike* whether there are or not, so a hike with none offers to find
 * some from its summary too.
 */
@Composable
internal fun WalkSummaryPhotosSection(
    photos: List<HikePhoto>,
    loadThumbnailBytes: suspend (HikePhoto) -> ByteArray?,
    onOpenPhoto: (String) -> Unit,
    onFindPhotos: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SummarySectionCard(title = stringResource(R.string.walk_summary_section_photos)) {
            if (photos.isNotEmpty()) {
                HikePhotoStrip(
                    photos = photos,
                    loadThumbnailBytes = loadThumbnailBytes,
                    onPhotoClick = { photo -> onOpenPhoto(photo.id) },
                    contentPadding = PaddingValues(horizontal = RowHorizontalPadding, vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                SummaryDivider()
            }
            FindPhotosRow(onClick = onFindPhotos)
        }
        if (photos.any { it.license != null }) {
            Text(
                text = stringResource(R.string.walk_summary_commons_attribution),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .testTag(OpenHikesTestTags.HIKE_COMMONS_ATTRIBUTION)
            )
        }
    }
}

@Composable
private fun FindPhotosRow(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = 12.dp)
            .testTag(OpenHikesTestTags.PHOTO_DISCOVERY_BUTTON)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.PhotoLibrary),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(PhotoRowIconSize)
        )
        Text(
            text = stringResource(R.string.walk_summary_find_photos),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Icon(
            painter = painterResource(OpenHikesIcons.ChevronRight),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(PhotoRowIconSize)
        )
    }
}

@Composable
private fun SummarySectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(horizontal = 4.dp, vertical = 6.dp)
                .semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(CardCornerRadius),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) { content() }
        }
    }
}

@Composable
private fun SummaryDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(horizontal = RowHorizontalPadding)
    )
}
