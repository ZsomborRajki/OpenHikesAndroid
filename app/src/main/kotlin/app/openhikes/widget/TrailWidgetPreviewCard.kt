package app.openhikes.widget

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.TrailWidgetPosition
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.model.widgetPosition
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.core.ui.format.rememberFormatterWords
import kotlin.math.roundToInt

/**
 * Material 3 Compose card mirroring [TrailGlanceWidget]'s visual surface using the identical
 * [TrailWidgetBitmapRenderer], [TrailWidgetPolicy], and [TrailWidgetFormatter] for deterministic
 * screenshot verification across widget footprints, themes, and font scales.
 */
@Composable
internal fun TrailWidgetPreviewCard(
    entry: TrailWidgetEntry,
    size: DpSize,
    distanceUnit: DistanceUnit,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val sizeClass = TrailWidgetSizeClass.fromDimensionsDp(size.width.value, size.height.value)
    Surface(
        shape = RoundedCornerShape(PREVIEW_CORNER_RADIUS_DP.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        modifier = modifier.size(size)
    ) {
        val recording = entry.recording
        val trail = entry.trail
        when {
            recording != null -> PreviewRecordingContent(
                snapshot = recording,
                weather = entry.weather,
                size = size,
                sizeClass = sizeClass,
                distanceUnit = distanceUnit,
                isDarkTheme = isDarkTheme
            )
            trail != null -> PreviewTrailContent(
                snapshot = trail,
                weather = entry.weather,
                size = size,
                sizeClass = sizeClass,
                distanceUnit = distanceUnit,
                isDarkTheme = isDarkTheme
            )
            else -> PreviewEmptyContent(isPinnedMissing = entry.isPinnedMissing)
        }
    }
}

@Composable
private fun PreviewRecordingContent(
    snapshot: SharedRecordingSnapshot,
    weather: SharedWeatherReading?,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    distanceUnit: DistanceUnit,
    isDarkTheme: Boolean
) {
    val words = rememberFormatterWords()
    val metrics = remember(snapshot, sizeClass, distanceUnit, words) {
        TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.recordingMetrics(snapshot, limit = sizeClass.metricLimit),
            unit = distanceUnit,
            words = words
        )
    }
    val spoken = remember(snapshot, metrics, weather, distanceUnit, words) {
        TrailWidgetFormatter.recordingAccessibilityDescription(snapshot, metrics, weather, distanceUnit, words)
    }
    val traceBitmap = rememberPreviewTrailBitmap(
        polyline = snapshot.polyline,
        pauseIndices = snapshot.pauseIndices,
        liveFix = snapshot.polyline.lastOrNull(),
        tintColorArgb = TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB,
        size = size,
        sizeClass = sizeClass,
        isDarkTheme = isDarkTheme
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics(mergeDescendants = true) { contentDescription = spoken }
    ) {
        Image(
            bitmap = traceBitmap,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(sizeClass.paddingDp.dp)
        ) {
            PreviewHeaderRow(metrics = metrics) {
                PreviewRecordingLeading(
                    isCapturingFixes = snapshot.isCapturingFixes,
                    weather = weather,
                    distanceUnit = distanceUnit
                )
            }
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun PreviewRecordingLeading(
    isCapturingFixes: Boolean,
    weather: SharedWeatherReading?,
    distanceUnit: DistanceUnit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val icon = if (isCapturingFixes) OpenHikesIcons.Record else OpenHikesIcons.Pause
        val tint = if (isCapturingFixes) {
            Color(TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(PREVIEW_INDICATOR_DP.dp)
        )
        if (weather != null) {
            Spacer(modifier = Modifier.width(PREVIEW_HEADER_GAP_DP.dp))
            Text(
                text = TrailWidgetFormatter.temperatureNarrow(weather, distanceUnit),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PreviewTrailContent(
    snapshot: SharedTrailSnapshot,
    weather: SharedWeatherReading?,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    distanceUnit: DistanceUnit,
    isDarkTheme: Boolean
) {
    val words = rememberFormatterWords()
    val metrics = remember(snapshot, sizeClass, distanceUnit, words) {
        TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.trailMetrics(snapshot, limit = sizeClass.metricLimit),
            unit = distanceUnit,
            words = words
        )
    }
    val spoken = remember(snapshot, metrics, weather, distanceUnit, words) {
        TrailWidgetFormatter.trailAccessibilityDescription(snapshot, metrics, weather, distanceUnit, words)
    }
    val tintColor = TrailWidgetBitmapRenderer.parseTintHex(snapshot.tintHex)
    val trailBitmap = rememberPreviewTrailBitmap(
        polyline = snapshot.polyline,
        pauseIndices = snapshot.pauseIndices,
        liveFix = snapshot.liveFix?.coordinate,
        tintColorArgb = tintColor,
        size = size,
        sizeClass = sizeClass,
        isDarkTheme = isDarkTheme,
        markEnds = true,
        position = snapshot.widgetPosition
    )

    Box(modifier = Modifier.fillMaxSize().semantics(mergeDescendants = true) { contentDescription = spoken }) {
        Image(
            bitmap = trailBitmap,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(sizeClass.paddingDp.dp)
        ) {
            PreviewHeaderRow(metrics = metrics) {
                if (weather != null) {
                    Text(
                        text = TrailWidgetFormatter.temperatureNarrow(weather, distanceUnit),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            PreviewTrailFooter(
                snapshot = snapshot,
                size = size,
                sizeClass = sizeClass,
                tintColor = tintColor,
                isDarkTheme = isDarkTheme
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun rememberPreviewTrailBitmap(
    polyline: List<app.openhikes.core.model.GeoCoordinate>,
    pauseIndices: List<Int>,
    liveFix: app.openhikes.core.model.GeoCoordinate?,
    tintColorArgb: Int,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    isDarkTheme: Boolean,
    markEnds: Boolean = false,
    position: TrailWidgetPosition? = null
) = LocalDensity.current.density.let { density ->
    remember(
        polyline, pauseIndices, liveFix, tintColorArgb, size, sizeClass, isDarkTheme, density, markEnds, position
    ) {
        TrailWidgetBitmapRenderer.renderTrailBitmap(
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            tintColorArgb = tintColorArgb,
            lineWidthPx = sizeClass.routeLineWidthDp * density,
            widthPx = (size.width.value * density).roundToInt(),
            heightPx = (size.height.value * density).roundToInt(),
            insetPx = (sizeClass.paddingDp + PREVIEW_CANVAS_INSET_DP) * density,
            isDarkTheme = isDarkTheme,
            markEnds = markEnds,
            position = position
        ).asImageBitmap()
    }
}

@Composable
private fun PreviewTrailFooter(
    snapshot: SharedTrailSnapshot,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    tintColor: Int,
    isDarkTheme: Boolean
) {
    if (sizeClass != TrailWidgetSizeClass.COMPACT && snapshot.title.isNotBlank()) {
        Text(
            text = snapshot.title,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (snapshot.progressFraction != null) {
            Spacer(modifier = Modifier.height(PREVIEW_PROGRESS_GAP_DP.dp))
        }
    }
    val progress = snapshot.progressFraction ?: return
    val density = LocalDensity.current.density
    val barBitmap = remember(progress, tintColor, size, sizeClass, isDarkTheme, density) {
        TrailWidgetBitmapRenderer.renderProgressBarBitmap(
            fraction = progress,
            tintColorArgb = tintColor,
            trackColorArgb = if (isDarkTheme) PREVIEW_TRACK_DARK else PREVIEW_TRACK_LIGHT,
            widthPx = ((size.width.value - sizeClass.paddingDp * 2) * density).roundToInt(),
            heightPx = (PREVIEW_PROGRESS_HEIGHT_DP * density).roundToInt()
        ).asImageBitmap()
    }
    Image(
        bitmap = barBitmap,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier
            .fillMaxWidth()
            .height(PREVIEW_PROGRESS_HEIGHT_DP.dp)
    )
}

@Composable
private fun PreviewHeaderRow(metrics: List<FormattedTrailWidgetMetric>, leading: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Box { leading() }
        if (metrics.isNotEmpty()) {
            Column(horizontalAlignment = Alignment.End) {
                metrics.forEach { metric ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = painterResource(iconForMetric(metric.kind)),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(PREVIEW_METRIC_ICON_DP.dp)
                        )
                        Spacer(modifier = Modifier.width(PREVIEW_METRIC_GAP_DP.dp))
                        Text(
                            text = metric.value,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = PREVIEW_METRIC_SP.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PreviewEmptyContent(isPinnedMissing: Boolean) {
    val message = if (isPinnedMissing) {
        stringResource(R.string.trail_widget_pinned_missing)
    } else {
        stringResource(R.string.trail_widget_empty_prompt)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(PREVIEW_EMPTY_PADDING_DP.dp)
            .semantics(mergeDescendants = true) { contentDescription = message },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Hiking),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(PREVIEW_EMPTY_ICON_DP.dp)
        )
        Spacer(modifier = Modifier.height(PREVIEW_EMPTY_GAP_DP.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private const val PREVIEW_CORNER_RADIUS_DP = 24
private const val PREVIEW_CANVAS_INSET_DP = 16
private const val PREVIEW_INDICATOR_DP = 12
private const val PREVIEW_HEADER_GAP_DP = 5
private const val PREVIEW_METRIC_ICON_DP = 11
private const val PREVIEW_METRIC_GAP_DP = 3
private const val PREVIEW_METRIC_SP = 11
private const val PREVIEW_PROGRESS_GAP_DP = 4
private const val PREVIEW_PROGRESS_HEIGHT_DP = 3
private const val PREVIEW_EMPTY_PADDING_DP = 10
private const val PREVIEW_EMPTY_ICON_DP = 24
private const val PREVIEW_EMPTY_GAP_DP = 4
private val PREVIEW_TRACK_LIGHT = AndroidColor.argb(72, 0, 0, 0)
private val PREVIEW_TRACK_DARK = AndroidColor.argb(96, 255, 255, 255)
