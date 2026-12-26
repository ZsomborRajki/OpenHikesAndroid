package app.openhikes.widget

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.TrailWidgetPosition
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.model.shareBehind
import app.openhikes.core.model.statsProfile
import app.openhikes.core.model.widgetPosition
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailWidgetFooter
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.core.ui.format.rememberFormatterWords
import app.openhikes.core.ui.format.rememberIs24HourClock
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Material 3 Compose card mirroring [TrailGlanceWidget]'s visual surface using the identical
 * [TrailWidgetBitmapRenderer], [TrailRibbonRenderer], [TrailWidgetFoot], [TrailWidgetPolicy], and
 * [TrailWidgetFormatter] for deterministic screenshot verification across widget footprints, themes,
 * and font scales. The pictures the launcher lays over its background are flattened onto the card's
 * ground first, so a golden is the same on every machine, and a recording's clock stands still.
 *
 * [zoneId] is the zone an arrival is written in; a test passes a fixed one.
 */
@Composable
internal fun TrailWidgetPreviewCard(
    entry: TrailWidgetEntry,
    size: DpSize,
    units: RegionalUnits,
    isDarkTheme: Boolean,
    zoneId: ZoneId,
    modifier: Modifier = Modifier,
    is24Hour: Boolean = rememberIs24HourClock()
) {
    val sizeClass = TrailWidgetSizeClass.fromDimensionsDp(size.width.value, size.height.value)
    val words = rememberFormatterWords()
    Surface(
        shape = RoundedCornerShape(WIDGET_CORNER_RADIUS_DP.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
        modifier = modifier.size(size)
    ) {
        val recording = entry.recording
        val trail = entry.trail
        when {
            recording != null -> PreviewRecordingContent(
                snapshot = recording,
                footer = TrailWidgetFooter.ofRecording(
                    snapshot = recording,
                    shown = sizeClass.metricLimit,
                    unit = units.distance,
                    words = words,
                    zoneId = zoneId,
                    is24Hour = is24Hour
                ),
                clockSeconds = recording.clockSecondsAt(entry.dateEpochMillis),
                weather = entry.weather,
                size = size,
                sizeClass = sizeClass,
                units = units,
                isDarkTheme = isDarkTheme
            )
            trail != null -> PreviewTrailContent(
                snapshot = trail,
                footer = TrailWidgetFooter.ofTrail(
                    snapshot = trail,
                    nowEpochMillis = entry.dateEpochMillis,
                    unit = units.distance,
                    words = words,
                    zoneId = zoneId,
                    is24Hour = is24Hour
                ),
                weather = entry.weather,
                size = size,
                sizeClass = sizeClass,
                units = units,
                isDarkTheme = isDarkTheme
            )
            else -> PreviewEmptyContent(isPinnedMissing = entry.isPinnedMissing)
        }
    }
}

@Composable
private fun PreviewRecordingContent(
    snapshot: SharedRecordingSnapshot,
    footer: TrailWidgetFooter,
    clockSeconds: Double,
    weather: SharedWeatherReading?,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    units: RegionalUnits,
    isDarkTheme: Boolean
) {
    val words = rememberFormatterWords()
    val metrics = remember(snapshot, sizeClass, units, words) {
        TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.recordingMetrics(snapshot, limit = sizeClass.metricLimit),
            unit = units.distance,
            words = words
        )
    }
    val spoken = remember(snapshot, metrics, weather, units, words, footer) {
        TrailWidgetFormatter.recordingAccessibilityDescription(
            snapshot,
            metrics,
            weather,
            units,
            words,
            footer = footer
        )
    }
    val plainFoot = rememberPreviewFoot(size, sizeClass, footer)
    val map = rememberPreviewMap(size, plainFoot, snapshot.polyline, snapshot.polyline.lastOrNull(), isDarkTheme)
    val foot = map.foot
    val headerWeather = weather.takeIf { foot.showsTemperature }
    val traceBitmap = rememberPreviewTrailBitmap(
        polyline = snapshot.polyline,
        pauseIndices = snapshot.pauseIndices,
        liveFix = snapshot.polyline.lastOrNull(),
        tintColorArgb = TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB,
        size = size,
        sizeClass = sizeClass,
        map = map
    )

    PreviewMapLayout(map, traceBitmap, spoken) {
        PreviewHeaderRow(
            metrics = foot.headerChips(metrics, headerWeather, units.temperature, hasIndicator = true)
        ) {
            PreviewRecordingLeading(
                isCapturingFixes = snapshot.isCapturingFixes,
                weather = headerWeather,
                units = units
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        PreviewFooterLine(footer = footer, foot = foot, clockSeconds = clockSeconds)
    }
}

@Composable
private fun PreviewRecordingLeading(isCapturingFixes: Boolean, weather: SharedWeatherReading?, units: RegionalUnits) {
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
            modifier = Modifier.size(HEADER_INDICATOR_DP.dp)
        )
        if (weather != null) {
            Spacer(modifier = Modifier.width(HEADER_GAP_DP.dp))
            Text(
                text = TrailWidgetFormatter.temperatureNarrow(weather, units.temperature),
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
    footer: TrailWidgetFooter?,
    weather: SharedWeatherReading?,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    units: RegionalUnits,
    isDarkTheme: Boolean
) {
    val words = rememberFormatterWords()
    val metrics = remember(snapshot, sizeClass, units, words) {
        TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.trailMetrics(snapshot, limit = sizeClass.metricLimit),
            unit = units.distance,
            words = words
        )
    }
    val spoken = remember(snapshot, metrics, weather, units, words, footer) {
        TrailWidgetFormatter.trailAccessibilityDescription(snapshot, metrics, weather, units, words, footer = footer)
    }
    val plainFoot = rememberPreviewFoot(size, sizeClass, footer, snapshot)
    val map = rememberPreviewMap(size, plainFoot, snapshot.polyline, snapshot.liveFix?.coordinate, isDarkTheme)
    val foot = map.foot
    val headerWeather = weather.takeIf { foot.showsTemperature }
    val tintColor = TrailWidgetBitmapRenderer.parseTintHex(snapshot.tintHex)
    val trailBitmap = rememberPreviewTrailBitmap(
        polyline = snapshot.polyline,
        pauseIndices = snapshot.pauseIndices,
        liveFix = snapshot.liveFix?.coordinate,
        tintColorArgb = tintColor,
        size = size,
        sizeClass = sizeClass,
        map = map,
        markEnds = true,
        position = snapshot.widgetPosition,
        ribbon = snapshot.statsProfile?.let { PreviewRibbon(it, snapshot.shareBehind) }
    )

    PreviewMapLayout(map, trailBitmap, spoken) {
        val chips = foot.headerChips(metrics, headerWeather, units.temperature)
        PreviewHeaderRow(metrics = chips) { PreviewWeatherLabel(headerWeather, units) }
        Spacer(modifier = Modifier.weight(1f))
        if (footer != null) PreviewFooterLine(footer = footer, foot = foot)
        snapshot.barFraction?.let { fraction ->
            if (footer != null) Spacer(modifier = Modifier.height(TrailWidgetFoot.SPACING_DP.dp))
            PreviewProgressBar(
                fraction = fraction,
                widthDp = size.width.value - sizeClass.paddingDp * 2,
                tintColor = tintColor,
                isDarkTheme = isDarkTheme
            )
        }
    }
}

@Composable
private fun PreviewWeatherLabel(weather: SharedWeatherReading?, units: RegionalUnits) {
    if (weather == null) return
    Text(
        text = TrailWidgetFormatter.temperatureNarrow(weather, units.temperature),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1
    )
}

@Composable
private fun rememberPreviewFoot(
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    footer: TrailWidgetFooter?,
    trail: SharedTrailSnapshot? = null
): TrailWidgetFoot {
    val fontScale = LocalDensity.current.fontScale
    return remember(size, sizeClass, footer, trail, fontScale) {
        TrailWidgetFoot.of(
            sizeClass = sizeClass,
            widthDp = size.width.value,
            heightDp = size.height.value,
            fontScale = fontScale,
            footer = footer,
            hasRibbon = trail?.statsProfile != null,
            hasBar = trail?.barFraction != null
        )
    }
}

@Composable
private fun PreviewMapLayout(
    map: TrailWidgetMap,
    bitmap: ImageBitmap,
    spoken: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val foot = map.foot
    val padding = foot.sizeClass.paddingDp.dp
    Box(modifier = Modifier.fillMaxSize().semantics(mergeDescendants = true) { contentDescription = spoken }) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        )
        val size = (TrailWidgetFoot.CREDIT_DP / foot.textScale).sp
        Text(
            text = map.creditText,
            modifier = Modifier.align(Alignment.BottomCenter).height(foot.creditHeightDp.dp),
            style = TextStyle(fontSize = size, lineHeight = size * 1.2f, textAlign = TextAlign.Center),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = map.creditLines
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = padding, top = padding, end = padding, bottom = foot.bottomPaddingDp.dp),
            content = content
        )
    }
}

/** What [TrailRibbonRenderer] draws along the card's bottom edge. */
private data class PreviewRibbon(val profile: TrailStatsProfile, val behind: ClosedFloatingPointRange<Double>?)

/** The trail's line with the [ribbon] under it, as the widget lays the one over the other. */
@Composable
@Suppress("LongParameterList")
private fun rememberPreviewTrailBitmap(
    polyline: List<GeoCoordinate>,
    pauseIndices: List<Int>,
    liveFix: GeoCoordinate?,
    tintColorArgb: Int,
    size: DpSize,
    sizeClass: TrailWidgetSizeClass,
    map: TrailWidgetMap,
    markEnds: Boolean = false,
    position: TrailWidgetPosition? = null,
    ribbon: PreviewRibbon? = null
): ImageBitmap {
    val density = LocalDensity.current.density
    val ground = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    return remember(
        polyline, pauseIndices, liveFix, tintColorArgb, size, sizeClass, map, markEnds, position,
        ribbon, density, ground, secondary
    ) {
        val foot = map.foot
        val widthPx = (size.width.value * density).roundToInt()
        val heightPx = (size.height.value * density).roundToInt()
        val line = TrailWidgetBitmapRenderer.renderTrailBitmap(
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            tintColorArgb = tintColorArgb,
            lineWidthPx = sizeClass.routeLineWidthDp * density,
            widthPx = widthPx,
            heightPx = heightPx,
            insetPx = (sizeClass.paddingDp + TrailWidgetFoot.LINE_EXTRA_INSET_DP) * density,
            insetTopPx = foot.lineTopInsetDp * density,
            insetBottomPx = foot.lineBottomInsetDp * density,
            map = map,
            markEnds = markEnds,
            position = position
        )
        val ribbonPx = (foot.ribbonHeightDp * density).roundToInt()
        val ribbonTop = heightPx - ribbonPx - (foot.creditHeightDp * density).roundToInt()
        val sideInsetPx = sizeClass.paddingDp * density
        val ribbonLayers = ribbon?.let { (profile, behind) ->
            listOfNotNull(
                TrailStatsBitmapRenderer.Layer(
                    TrailRibbonRenderer.renderGround(profile, widthPx, ribbonPx, sideInsetPx, density),
                    tintArgb = secondary,
                    topPx = ribbonTop
                ),
                behind?.let {
                    TrailStatsBitmapRenderer.Layer(
                        TrailRibbonRenderer.renderBehind(
                            profile,
                            it,
                            tintColorArgb,
                            widthPx,
                            ribbonPx,
                            sideInsetPx,
                            density
                        ),
                        topPx = ribbonTop
                    )
                }
            )
        }.orEmpty()
        TrailStatsBitmapRenderer
            .flatten(ground, listOf(TrailStatsBitmapRenderer.Layer(line)) + ribbonLayers)
            .asImageBitmap()
    }
}

/** The bottom line, as the widget writes it. [clockSeconds] is what a recording's clock reads. */
@Composable
private fun PreviewFooterLine(footer: TrailWidgetFooter, foot: TrailWidgetFoot, clockSeconds: Double = 0.0) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (footer.isPaused) {
            PreviewFooterGlyph(icon = OpenHikesIcons.Pause, tint = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            text = when (val lead = footer.lead) {
                is TrailWidgetFooter.Lead.Clock -> clockText(clockSeconds)
                is TrailWidgetFooter.Lead.Words -> lead.text
            },
            style = TextStyle(fontSize = foot.leadSp.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        val arrival = footer.arrival
        val metric = footer.metric?.takeIf { foot.showsMetric }
        when {
            arrival != null && foot.arrival == TrailWidgetFoot.ArrivalForm.WORDS -> PreviewFooterTrailing(arrival.words)
            arrival != null && foot.arrival == TrailWidgetFoot.ArrivalForm.TIME -> {
                PreviewFooterGlyph(icon = OpenHikesIcons.Flag, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                PreviewFooterTrailing(arrival.time)
            }
            metric != null -> {
                PreviewFooterGlyph(
                    icon = iconForMetric(metric.kind),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                PreviewFooterTrailing(metric.value)
            }
        }
    }
}

/** As the widget's `Chronometer` reads, spelled out because the preview tool lacks the platform's words for it. */
private fun clockText(seconds: Double): String {
    val whole = seconds.toLong()
    val hours = whole / SECONDS_PER_HOUR
    val minutes = whole % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
    val rest = whole % SECONDS_PER_MINUTE
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, rest)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, rest)
    }
}

@Composable
private fun PreviewFooterTrailing(text: String) {
    Text(
        text = text,
        style = TextStyle(fontSize = TrailWidgetFoot.TRAILING_SP.sp, fontWeight = FontWeight.Medium),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1
    )
}

@Composable
private fun PreviewFooterGlyph(icon: Int, tint: Color) {
    Row {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(TrailWidgetFoot.GLYPH_DP.dp)
        )
        Spacer(modifier = Modifier.width(TrailWidgetFoot.GLYPH_GAP_DP.dp))
    }
}

@Composable
private fun PreviewProgressBar(fraction: Double, widthDp: Float, tintColor: Int, isDarkTheme: Boolean) {
    val density = LocalDensity.current.density
    val barBitmap = remember(fraction, widthDp, tintColor, isDarkTheme, density) {
        TrailWidgetBitmapRenderer.renderProgressBarBitmap(
            fraction = fraction,
            tintColorArgb = tintColor,
            trackColorArgb = if (isDarkTheme) TRACK_DARK_ARGB else TRACK_LIGHT_ARGB,
            widthPx = (widthDp * density).roundToInt(),
            heightPx = (TrailWidgetFoot.BAR_HEIGHT_DP * density).roundToInt()
        ).asImageBitmap()
    }
    Image(
        bitmap = barBitmap,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier
            .fillMaxWidth()
            .height(TrailWidgetFoot.BAR_HEIGHT_DP.dp)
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
                            modifier = Modifier.size(TrailWidgetFoot.GLYPH_DP.dp)
                        )
                        Spacer(modifier = Modifier.width(TrailWidgetFoot.GLYPH_GAP_DP.dp))
                        Text(
                            text = metric.value,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = TrailWidgetFoot.TRAILING_SP.sp,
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

private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val PREVIEW_EMPTY_PADDING_DP = 10
private const val PREVIEW_EMPTY_ICON_DP = 24
private const val PREVIEW_EMPTY_GAP_DP = 4
