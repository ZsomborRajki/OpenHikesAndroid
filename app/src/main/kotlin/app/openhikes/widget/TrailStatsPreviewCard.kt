package app.openhikes.widget

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailStatsPresentation
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.core.ui.format.rememberFormatterWords
import app.openhikes.core.ui.format.rememberIs24HourClock
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Material 3 Compose card mirroring [TrailStatsGlanceWidget] for screenshot tests: the same
 * [TrailStatsSubject], [TrailStatsLayout] and [TrailStatsBitmapRenderer], so the goldens show what
 * the widget says and which parts it drops at a size and text scale. The widget's pictures are
 * layers the launcher tints and lays over its background; here they are flattened onto the card's
 * ground first, so a golden is the same on every machine.
 *
 * [zoneId] is the zone clock times are written in; a test passes a fixed one, so an arrival or a
 * recording's start reads the same on every machine.
 */
@Composable
internal fun TrailStatsPreviewCard(
    entry: TrailWidgetEntry,
    size: DpSize,
    units: RegionalUnits,
    zoneId: ZoneId,
    modifier: Modifier = Modifier,
    is24Hour: Boolean = rememberIs24HourClock()
) {
    val ground = MaterialTheme.colorScheme.surfaceContainerHigh
    Surface(
        shape = RoundedCornerShape(TrailStatsLayout.CORNER_RADIUS_DP.dp),
        color = ground,
        modifier = modifier.size(size)
    ) {
        val words = rememberFormatterWords()
        val subject = remember(entry, units, words, zoneId, is24Hour) {
            TrailStatsSubject.of(entry, units.distance, words, zoneId, is24Hour)
        }
        if (subject == null) {
            PreviewEmptyContent(isPinnedMissing = entry.isPinnedMissing)
            return@Surface
        }
        val fontScale = LocalConfiguration.current.fontScale
        val temperature = entry.weather?.let { TrailWidgetFormatter.temperatureNarrow(it, units.temperature) }
        val layout = remember(size, fontScale, subject, temperature) {
            TrailStatsLayout.of(
                size.width.value,
                size.height.value,
                fontScale,
                subject.presentation,
                PaintTextMeasure,
                temperature
            )
        }
        val spoken = subject.presentation.accessibilityDescription(
            showing = if (layout.isLarge) TrailStatsPresentation.Detail.GRID else TrailStatsPresentation.Detail.LINES,
            weatherSpoken = entry.weather?.let { TrailWidgetFormatter.temperatureSpoken(it, units.temperature) }
        )
        val panel = PreviewPanel(subject = subject, layout = layout, temperature = temperature, ground = ground)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics(mergeDescendants = true) { contentDescription = spoken }
        ) {
            if (layout.isLarge) {
                PreviewLarge(subject = subject, layout = layout, size = size, panel = panel)
            } else {
                PreviewMedium(subject = subject, layout = layout, size = size, panel = panel)
            }
        }
    }
}

private class PreviewPanel(
    val subject: TrailStatsSubject,
    val layout: TrailStatsLayout,
    val temperature: String?,
    val ground: Color
)

@Composable
private fun PreviewMedium(subject: TrailStatsSubject, layout: TrailStatsLayout, size: DpSize, panel: PreviewPanel) {
    val presentation = subject.presentation
    Row(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(
                    start = TrailStatsLayout.MARGIN_DP.dp,
                    top = TrailStatsLayout.MARGIN_DP.dp,
                    end = TrailStatsLayout.PANEL_GAP_DP.dp,
                    bottom = TrailStatsLayout.MARGIN_DP.dp
                )
        ) {
            PreviewHeading(presentation = presentation, layout = layout)
            Spacer(modifier = Modifier.weight(1f))
            val progress = presentation.progress
            if (progress != null && layout.showsProgress) {
                PreviewProgress(progress, subject.map.tintArgb, layout.figuresWidthDp(size.width.value), panel.ground)
            }
            PreviewLines(lines = presentation.lines.take(layout.lineCount), sizeSp = layout.lineSp)
        }
        PreviewPanelBox(panel = panel)
    }
}

@Composable
private fun PreviewLarge(subject: TrailStatsSubject, layout: TrailStatsLayout, size: DpSize, panel: PreviewPanel) {
    val presentation = subject.presentation
    Column(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxWidth().height(layout.panelHeightDp.dp)) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(
                        start = TrailStatsLayout.MARGIN_DP.dp,
                        top = TrailStatsLayout.MARGIN_DP.dp,
                        end = TrailStatsLayout.PANEL_GAP_DP.dp
                    )
            ) {
                PreviewHeading(presentation = presentation, layout = layout)
                Spacer(modifier = Modifier.weight(1f))
                val progress = presentation.progress
                if (progress != null && layout.showsProgress) {
                    PreviewProgress(
                        progress,
                        subject.map.tintArgb,
                        layout.figuresWidthDp(size.width.value),
                        panel.ground
                    )
                }
            }
            PreviewPanelBox(panel = panel)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(
                    start = TrailStatsLayout.MARGIN_DP.dp,
                    top = TrailStatsLayout.BLOCK_SPACING_DP.dp,
                    end = TrailStatsLayout.MARGIN_DP.dp,
                    bottom = TrailStatsLayout.MARGIN_DP.dp
                )
        ) {
            PreviewGrid(
                metrics = presentation.grid.take(layout.gridCount),
                layout = layout,
                isProminent = presentation.isGridProminent
            )
            val profile = presentation.profile
            if (profile != null && layout.profileHeightDp > 0f) {
                if (layout.gridCount > 0) Spacer(modifier = Modifier.height(TrailStatsLayout.BLOCK_SPACING_DP.dp))
                PreviewProfile(
                    profile = profile,
                    tintArgb = subject.map.tintArgb,
                    widthDp = size.width.value - 2 * TrailStatsLayout.MARGIN_DP,
                    heightDp = layout.profileHeightDp,
                    ground = panel.ground
                )
            }
        }
    }
}

@Composable
private fun PreviewHeading(presentation: TrailStatsPresentation, layout: TrailStatsLayout) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val glyph = when (presentation.stateGlyph) {
                TrailStatsPresentation.StateGlyph.RECORDING ->
                    OpenHikesIcons.Record to Color(TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB)
                TrailStatsPresentation.StateGlyph.PAUSED -> OpenHikesIcons.Pause to secondary
                null -> null
            }
            if (glyph != null) {
                Icon(
                    painter = painterResource(glyph.first),
                    contentDescription = null,
                    tint = glyph.second,
                    modifier = Modifier.size(TrailStatsLayout.STATE_GLYPH_DP.dp)
                )
                Spacer(modifier = Modifier.width(TrailStatsLayout.GLYPH_SPACING_DP.dp))
            }
            PreviewText(presentation.title, TrailStatsLayout.TITLE_SP, secondary, FontWeight.Medium)
        }
        PreviewText(
            text = presentation.heading,
            sizeSp = layout.headingSp,
            color = MaterialTheme.colorScheme.onSurface,
            weight = FontWeight.Bold,
            maxLines = layout.headingLines
        )
        if (layout.showsDetail) PreviewDetail(presentation, layout.detailSp)
    }
}

/** The line under the heading, as [TrailStatsWidgetContent] writes it. */
@Composable
private fun PreviewDetail(presentation: TrailStatsPresentation, sizeSp: Float) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val detail = presentation.detail
    if (detail != null) {
        PreviewText(detail, sizeSp, secondary, FontWeight.Medium)
    } else if (presentation.chips.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            presentation.chips.forEachIndexed { index, chip ->
                if (index > 0) Spacer(modifier = Modifier.width(TrailStatsLayout.CHIP_SPACING_DP.dp))
                PreviewGlyph(iconForMetric(chip.kind))
                Spacer(modifier = Modifier.width(TrailStatsLayout.GLYPH_SPACING_DP.dp))
                PreviewText(chip.value, sizeSp, secondary, FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun PreviewGlyph(icon: Int) {
    Icon(
        painter = painterResource(icon),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(TrailStatsLayout.GLYPH_DP.dp)
    )
}

@Composable
private fun PreviewText(
    text: String,
    sizeSp: Float,
    color: Color,
    weight: FontWeight,
    modifier: Modifier = Modifier,
    maxLines: Int = 1
) {
    Text(
        text = text,
        style = TextStyle(fontSize = sizeSp.sp, fontWeight = weight),
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
private fun PreviewProgress(progress: TrailStatsPresentation.Progress, tintArgb: Int, widthDp: Float, ground: Color) {
    val density = LocalDensity.current.density
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val bar = remember(progress, tintArgb, widthDp, ground, secondary, density) {
        val widthPx = (widthDp * density).roundToInt()
        val heightPx = (TrailStatsLayout.PROGRESS_BAR_DP * density).roundToInt()
        TrailStatsBitmapRenderer.flatten(
            groundArgb = ground.toArgb(),
            layers = listOf(
                TrailStatsBitmapRenderer.Layer(
                    TrailStatsBitmapRenderer.renderBarTrack(widthPx, heightPx),
                    tintArgb = secondary.toArgb()
                ),
                TrailStatsBitmapRenderer.Layer(
                    TrailStatsBitmapRenderer.renderBarFill(progress.fraction, tintArgb, widthPx, heightPx)
                )
            )
        ).asImageBitmap()
    }
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            bitmap = bar,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxWidth().height(TrailStatsLayout.PROGRESS_BAR_DP.dp)
        )
        Spacer(modifier = Modifier.height(TrailStatsLayout.PROGRESS_FIGURE_GAP_DP.dp))
        PreviewText(progress.percent, TrailStatsLayout.PERCENT_SP, secondary, FontWeight.Medium)
    }
}

@Composable
private fun PreviewLines(lines: List<TrailStatsPresentation.Line>, sizeSp: Float) {
    if (lines.isEmpty()) return
    Spacer(modifier = Modifier.height(TrailStatsLayout.LINES_TOP_SPACING_DP.dp))
    lines.forEachIndexed { index, line ->
        if (index > 0) Spacer(modifier = Modifier.height(TrailStatsLayout.LINE_SPACING_DP.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PreviewGlyph(iconForLine(line.glyph))
            Spacer(modifier = Modifier.width(TrailStatsLayout.GLYPH_SPACING_DP.dp))
            PreviewText(line.text, sizeSp, MaterialTheme.colorScheme.onSurface, FontWeight.Medium)
        }
    }
}

@Composable
private fun PreviewGrid(metrics: List<FormattedTrailWidgetMetric>, layout: TrailStatsLayout, isProminent: Boolean) {
    val columns = layout.gridColumns
    val valueSp = layout.gridValueSp
    val labelSp = layout.gridLabelSp
    val rowSpacing = if (isProminent) {
        TrailStatsLayout.PROMINENT_GRID_ROW_SPACING_DP
    } else {
        TrailStatsLayout.GRID_ROW_SPACING_DP
    }
    metrics.chunked(columns.coerceAtLeast(1)).forEachIndexed { rowIndex, row ->
        if (rowIndex > 0) Spacer(modifier = Modifier.height(rowSpacing.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            for (column in 0 until columns) {
                val metric = row.getOrNull(column)
                Column(modifier = Modifier.weight(1f)) {
                    if (metric != null) {
                        PreviewText(metric.value, valueSp, MaterialTheme.colorScheme.onSurface, FontWeight.Bold)
                        PreviewText(
                            metric.spokenLabel,
                            labelSp,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewProfile(profile: TrailStatsProfile, tintArgb: Int, widthDp: Float, heightDp: Float, ground: Color) {
    val density = LocalDensity.current.density
    val bitmap = remember(profile, tintArgb, widthDp, heightDp, ground, density) {
        val line = TrailStatsBitmapRenderer.renderProfile(
            profile = profile,
            tintColorArgb = tintArgb,
            widthPx = (widthDp * density).roundToInt(),
            heightPx = (heightDp * density).roundToInt(),
            density = density
        )
        TrailStatsBitmapRenderer.flatten(ground.toArgb(), listOf(TrailStatsBitmapRenderer.Layer(line)))
            .asImageBitmap()
    }
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier.fillMaxWidth().height(heightDp.dp)
    )
}

@Composable
private fun PreviewPanelBox(panel: PreviewPanel) {
    val density = LocalDensity.current.density
    val layout = panel.layout
    val map = panel.subject.map
    val panelColor = MaterialTheme.colorScheme.surfaceVariant
    val bitmap = remember(map, layout, panel.ground, panelColor, density) {
        val widthPx = (layout.panelWidthDp * density).roundToInt()
        val heightPx = (layout.panelHeightDp * density).roundToInt()
        val field = TrailStatsBitmapRenderer.renderPanelField(
            widthPx = widthPx,
            heightPx = heightPx,
            innerCornerRadiusPx = if (layout.isLarge) TrailStatsLayout.PANEL_INNER_CORNER_DP * density else 0f
        )
        val line = TrailStatsBitmapRenderer.renderPanelLine(
            polyline = map.polyline,
            pauseIndices = map.pauseIndices,
            liveFix = map.liveFix,
            tintColorArgb = map.tintArgb,
            widthPx = widthPx,
            heightPx = heightPx,
            lineWidthPx = TrailStatsLayout.PANEL_LINE_WIDTH_DP * density,
            insetPx = TrailStatsLayout.PANEL_INSET_DP * density,
            topPx = layout.panelLineTopDp * density
        )
        TrailStatsBitmapRenderer.flatten(
            groundArgb = panel.ground.toArgb(),
            layers = listOf(
                TrailStatsBitmapRenderer.Layer(field, tintArgb = panelColor.toArgb()),
                TrailStatsBitmapRenderer.Layer(line)
            )
        ).asImageBitmap()
    }
    Box(modifier = Modifier.width(layout.panelWidthDp.dp).fillMaxHeight()) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        )
        val temperature = panel.temperature
        val weatherSp = layout.weatherSp
        if (temperature != null && weatherSp != null) {
            PreviewText(
                text = temperature,
                sizeSp = weatherSp,
                color = MaterialTheme.colorScheme.onSurface,
                weight = FontWeight.Medium,
                modifier = Modifier
                    .padding(TrailStatsLayout.WEATHER_INSET_DP.dp)
                    .background(panel.ground, RoundedCornerShape(TrailStatsLayout.WEATHER_CORNER_DP.dp))
                    .padding(
                        horizontal = TrailStatsLayout.WEATHER_PADDING_H_DP.dp,
                        vertical = TrailStatsLayout.WEATHER_PADDING_V_DP.dp
                    )
            )
        }
    }
}
