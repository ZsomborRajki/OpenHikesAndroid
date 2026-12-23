package app.openhikes.widget

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.PreviewSizeMode
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.WallClockChange
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.model.TrailWidgetEntry
import app.openhikes.core.model.TrailWidgetPosition
import app.openhikes.core.model.widgetPosition
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.ResourceFormatterWords
import app.openhikes.core.ui.format.TrailStatsPresentation
import app.openhikes.core.ui.format.TrailWidgetFormatter
import app.openhikes.core.ui.format.TrailWidgetWords
import app.openhikes.core.ui.format.is24HourClock
import dagger.hilt.android.EntryPointAccessors
import java.io.IOException
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

/**
 * The Trail Stats home screen widget: the figures of the trail the Trail widget would show, or of
 * the recording that outranks it, with the map kept to a narrow panel beside them. The large size
 * adds a grid of figures and the route's elevation profile with the hiker's place on it.
 *
 * **One subject, decided once.** It reads the same pins, snapshot store and [TrailWidgetPolicy]
 * as [TrailGlanceWidget], through the same live session, so the two widgets never disagree about
 * what they show: a recording outranks a followed or pinned trail on both, and a pinned hike that
 * is gone reads the same on both. It shares the Trail widget's setup screen too, so a pin is made
 * the same way for either.
 *
 * **Taps only show.** The whole widget is one tap target, opening what it shows through the
 * exported `openhikes://` links that never start, stop or discard a recording.
 *
 * The sizes are exact rather than responsive: the panel and the profile are bitmaps drawn to the
 * widget's real size, and [TrailStatsLayout] drops parts against its real height.
 */
class TrailStatsGlanceWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition

    override val sizeMode: SizeMode = SizeMode.Exact

    override val previewSizeMode: PreviewSizeMode = SizeMode.Responsive(setOf(MEDIUM_SIZE, LARGE_SIZE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideTrailWidgetSession(context, id, TrailStatsDrawing)
    }

    /**
     * The widget picker's picture: a placeholder walk, never a hike from the hiker's library, in the
     * hiker's units and language.
     */
    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val settings = EntryPointAccessors.fromApplication(
            context.applicationContext,
            TrailGlanceWidget.TrailWidgetEntryPoint::class.java
        ).userSettingsRepository()
        val units = runCatching { settings.userSettings.first().units }
            .recoverCatching { error -> if (error is IOException) RegionalUnits() else throw error }
            .getOrDefault(RegionalUnits())
        provideContent {
            GlanceTheme {
                TrailStatsWidgetContent(
                    entry = TrailWidgetPreviewData.followedTrailEntry(),
                    units = units,
                    is24Hour = context.is24HourClock()
                )
            }
        }
    }

    companion object {
        /** The picker's two sizes: four cells by two, and four by four. */
        val MEDIUM_SIZE = DpSize(300.dp, 155.dp)
        val LARGE_SIZE = DpSize(300.dp, 320.dp)
    }
}

/**
 * BroadcastReceiver registering [TrailStatsGlanceWidget] with Android's AppWidgetManager.
 *
 * Android's *Use 24-hour format* switch announces itself as a time change, as a new time does; a new
 * time zone has a word of its own. Each changes the clock times this widget and the Trail widget
 * draw, so both are drawn again at once, even when nothing else would redraw them (a paused
 * recording), and so is this one's picture in the picker. A new time also reaches the notification
 * and the snapshot of an outing under way, before the widgets are drawn ([WallClockChange]).
 */
class TrailStatsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrailStatsGlanceWidget()

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED) {
            val entryPoint = EntryPointAccessors.fromApplication(
                context.applicationContext,
                TrailGlanceWidget.TrailWidgetEntryPoint::class.java
            )
            entryPoint.wallClockChange().onTimeChanged()
            entryPoint.trailStatsWidgetPreviews().onConfigurationChanged()
            return
        }
        super.onReceive(context, intent)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        onTrailWidgetsDeleted(context, appWidgetIds)
    }
}

/**
 * What one Trail Stats widget draws: the words, and the trail's line for its panel. Worked out
 * from the entry the shared policy resolved, so the Glance widget and its preview card agree.
 */
internal class TrailStatsSubject(val presentation: TrailStatsPresentation, val map: TrailStatsMap) {
    companion object {
        fun of(
            entry: TrailWidgetEntry,
            unit: DistanceUnit,
            words: TrailWidgetWords,
            zoneId: ZoneId = ZoneId.systemDefault(),
            is24Hour: Boolean? = null
        ): TrailStatsSubject? {
            val recording = entry.recording
            val trail = entry.trail
            return when {
                recording != null -> TrailStatsSubject(
                    presentation = TrailWidgetFormatter.recordingStats(
                        snapshot = recording,
                        nowEpochMillis = entry.dateEpochMillis,
                        unit = unit,
                        words = words,
                        zoneId = zoneId,
                        is24Hour = is24Hour
                    ),
                    map = TrailStatsMap(
                        polyline = recording.polyline,
                        pauseIndices = recording.pauseIndices,
                        liveFix = recording.polyline.lastOrNull(),
                        tintArgb = TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB
                    )
                )
                trail != null -> TrailStatsSubject(
                    presentation = TrailWidgetFormatter.trailStats(
                        snapshot = trail,
                        nowEpochMillis = entry.dateEpochMillis,
                        unit = unit,
                        words = words,
                        zoneId = zoneId,
                        is24Hour = is24Hour
                    ),
                    map = TrailStatsMap(
                        polyline = trail.polyline,
                        pauseIndices = trail.pauseIndices,
                        liveFix = trail.liveFix?.coordinate,
                        tintArgb = TrailWidgetBitmapRenderer.parseTintHex(trail.tintHex),
                        markEnds = true,
                        position = trail.widgetPosition
                    )
                )
                else -> null
            }
        }
    }
}

/** The line the panel draws, and the color the bar and the profile take from it. */
internal data class TrailStatsMap(
    val polyline: List<GeoCoordinate>,
    val pauseIndices: List<Int>,
    val liveFix: GeoCoordinate?,
    val tintArgb: Int,
    val markEnds: Boolean = false,
    val position: TrailWidgetPosition? = null
) {
    fun renderLine(layout: TrailStatsLayout, density: Float, widthPx: Int, heightPx: Int) =
        TrailStatsBitmapRenderer.renderPanelLine(
            polyline = polyline,
            pauseIndices = pauseIndices,
            liveFix = liveFix,
            tintColorArgb = tintArgb,
            widthPx = widthPx,
            heightPx = heightPx,
            lineWidthPx = TrailStatsLayout.PANEL_LINE_WIDTH_DP * density,
            insetPx = TrailStatsLayout.PANEL_INSET_DP * density,
            topPx = layout.panelLineTopDp * density,
            markEnds = markEnds,
            position = position
        )
}

/** How a placed Trail Stats widget is drawn in its live session, on the clock the session read. */
internal val TrailStatsDrawing: TrailWidgetDrawing = { entry, units, _, is24Hour, _ ->
    TrailStatsWidgetContent(entry = entry, units = units, is24Hour = is24Hour)
}

@Composable
internal fun TrailStatsWidgetContent(
    entry: TrailWidgetEntry,
    units: RegionalUnits,
    is24Hour: Boolean,
    modifier: GlanceModifier = GlanceModifier,
    measure: TrailStatsTextMeasure = PaintTextMeasure
) {
    val context = LocalContext.current
    val rootModifier = modifier
        .fillMaxSize()
        .appWidgetBackground()
        .background(GlanceTheme.colors.widgetBackground)
        .cornerRadius(TrailStatsLayout.CORNER_RADIUS_DP.dp)
        .clickable(actionStartActivity(buildWidgetLaunchIntent(context, entry.deepLink)))
    val subject = TrailStatsSubject.of(
        entry = entry,
        unit = units.distance,
        words = ResourceFormatterWords(context),
        is24Hour = is24Hour
    )
    if (subject == null) {
        EmptyGlanceContent(isPinnedMissing = entry.isPinnedMissing, modifier = rootModifier)
        return
    }
    val size = LocalSize.current
    val weather = entry.weather
    val temperature = weather?.let { TrailWidgetFormatter.temperatureNarrow(it, units.temperature) }
    val layout = TrailStatsLayout.of(
        widthDp = size.width.value,
        heightDp = size.height.value,
        fontScale = context.resources.configuration.fontScale,
        presentation = subject.presentation,
        measure = measure,
        temperature = temperature
    )
    val spoken = subject.presentation.accessibilityDescription(
        showing = if (layout.isLarge) TrailStatsPresentation.Detail.GRID else TrailStatsPresentation.Detail.LINES,
        weatherSpoken = weather?.let { TrailWidgetFormatter.temperatureSpoken(it, units.temperature) }
    )
    val panel = StatsPanel(subject = subject, layout = layout, temperature = temperature)
    Box(modifier = rootModifier.semantics { contentDescription = spoken }) {
        if (layout.isLarge) {
            LargeStats(subject = subject, layout = layout, panel = panel)
        } else {
            MediumStats(subject = subject, layout = layout, panel = panel)
        }
    }
}

/** The panel's size and what stands on it, drawn by [StatsPanelBox]. */
private class StatsPanel(val subject: TrailStatsSubject, val layout: TrailStatsLayout, val temperature: String?)

@Composable
private fun MediumStats(subject: TrailStatsSubject, layout: TrailStatsLayout, panel: StatsPanel) {
    val presentation = subject.presentation
    Row(modifier = GlanceModifier.fillMaxSize()) {
        Column(
            modifier = GlanceModifier
                .defaultWeight()
                .fillMaxHeight()
                .padding(
                    start = TrailStatsLayout.MARGIN_DP.dp,
                    top = TrailStatsLayout.MARGIN_DP.dp,
                    end = TrailStatsLayout.PANEL_GAP_DP.dp,
                    bottom = TrailStatsLayout.MARGIN_DP.dp
                )
        ) {
            StatsHeading(presentation = presentation, layout = layout)
            Spacer(modifier = GlanceModifier.defaultWeight())
            val progress = presentation.progress
            if (progress != null && layout.showsProgress) {
                StatsProgress(progress = progress, tintArgb = subject.map.tintArgb, layout = layout)
            }
            StatsLines(lines = presentation.lines.take(layout.lineCount), sizeSp = layout.lineSp)
        }
        StatsPanelBox(panel = panel)
    }
}

@Composable
private fun LargeStats(subject: TrailStatsSubject, layout: TrailStatsLayout, panel: StatsPanel) {
    val presentation = subject.presentation
    Column(modifier = GlanceModifier.fillMaxSize()) {
        Row(modifier = GlanceModifier.fillMaxWidth().height(layout.panelHeightDp.dp)) {
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight()
                    .padding(
                        start = TrailStatsLayout.MARGIN_DP.dp,
                        top = TrailStatsLayout.MARGIN_DP.dp,
                        end = TrailStatsLayout.PANEL_GAP_DP.dp
                    )
            ) {
                StatsHeading(presentation = presentation, layout = layout)
                Spacer(modifier = GlanceModifier.defaultWeight())
                val progress = presentation.progress
                if (progress != null && layout.showsProgress) {
                    StatsProgress(progress = progress, tintArgb = subject.map.tintArgb, layout = layout)
                }
            }
            StatsPanelBox(panel = panel)
        }
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight()
                .padding(
                    start = TrailStatsLayout.MARGIN_DP.dp,
                    top = TrailStatsLayout.BLOCK_SPACING_DP.dp,
                    end = TrailStatsLayout.MARGIN_DP.dp,
                    bottom = TrailStatsLayout.MARGIN_DP.dp
                )
        ) {
            StatsGrid(
                metrics = presentation.grid.take(layout.gridCount),
                layout = layout,
                isProminent = presentation.isGridProminent
            )
            val profile = presentation.profile
            if (profile != null && layout.profileHeightDp > 0f) {
                if (layout.gridCount > 0) Spacer(modifier = GlanceModifier.height(TrailStatsLayout.BLOCK_SPACING_DP.dp))
                StatsProfileImage(profile = profile, tintArgb = subject.map.tintArgb, heightDp = layout.profileHeightDp)
            }
        }
    }
}

@Composable
private fun StatsHeading(presentation: TrailStatsPresentation, layout: TrailStatsLayout) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val glyph = when (presentation.stateGlyph) {
                TrailStatsPresentation.StateGlyph.RECORDING ->
                    OpenHikesIcons.Record to ColorProvider(Color(TrailWidgetBitmapRenderer.RECORDING_TINT_ARGB))
                TrailStatsPresentation.StateGlyph.PAUSED -> OpenHikesIcons.Pause to GlanceTheme.colors.onSurfaceVariant
                null -> null
            }
            if (glyph != null) {
                StateGlyphImage(icon = glyph.first, tint = glyph.second)
                Spacer(modifier = GlanceModifier.width(TrailStatsLayout.GLYPH_SPACING_DP.dp))
            }
            Text(
                text = presentation.title,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = TrailStatsLayout.TITLE_SP.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
        Text(
            text = presentation.heading,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = layout.headingSp.sp,
                fontWeight = FontWeight.Bold
            ),
            maxLines = layout.headingLines
        )
        if (layout.showsDetail) StatsDetail(presentation, sizeSp = layout.detailSp)
    }
}

/** The line under the heading: the way ahead or the recording's start, or a trail's climb and descent. */
@Composable
private fun StatsDetail(presentation: TrailStatsPresentation, sizeSp: Float) {
    val detail = presentation.detail
    val style = TextStyle(
        color = GlanceTheme.colors.onSurfaceVariant,
        fontSize = sizeSp.sp,
        fontWeight = FontWeight.Medium
    )
    if (detail != null) {
        Text(text = detail, style = style, maxLines = 1)
    } else if (presentation.chips.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            presentation.chips.forEachIndexed { index, chip ->
                if (index > 0) Spacer(modifier = GlanceModifier.width(TrailStatsLayout.CHIP_SPACING_DP.dp))
                GlyphImage(icon = iconForMetric(chip.kind))
                Spacer(modifier = GlanceModifier.width(TrailStatsLayout.GLYPH_SPACING_DP.dp))
                Text(text = chip.value, style = style, maxLines = 1)
            }
        }
    }
}

@Composable
private fun StateGlyphImage(icon: Int, tint: ColorProvider) {
    Image(
        provider = ImageProvider(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(tint),
        modifier = GlanceModifier.size(TrailStatsLayout.STATE_GLYPH_DP.dp)
    )
}

@Composable
private fun GlyphImage(icon: Int) {
    Image(
        provider = ImageProvider(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
        modifier = GlanceModifier.size(TrailStatsLayout.GLYPH_DP.dp)
    )
}

/**
 * The bar: a track the launcher tints with the secondary text color, and the share done in the
 * hike's color over it. See [TrailStatsBitmapRenderer] for why the track is a mask.
 */
@Composable
private fun StatsProgress(progress: TrailStatsPresentation.Progress, tintArgb: Int, layout: TrailStatsLayout) {
    val density = LocalContext.current.resources.displayMetrics.density
    val widthPx = (layout.figuresWidthDp(LocalSize.current.width.value) * density).roundToInt()
    val heightPx = (TrailStatsLayout.PROGRESS_BAR_DP * density).roundToInt()
    val barModifier = GlanceModifier.fillMaxWidth().height(TrailStatsLayout.PROGRESS_BAR_DP.dp)
    Column(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = barModifier) {
            Image(
                provider = ImageProvider(TrailStatsBitmapRenderer.renderBarTrack(widthPx, heightPx)),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                modifier = barModifier
            )
            Image(
                provider = ImageProvider(
                    TrailStatsBitmapRenderer.renderBarFill(progress.fraction, tintArgb, widthPx, heightPx)
                ),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = barModifier
            )
        }
        Spacer(modifier = GlanceModifier.height(TrailStatsLayout.PROGRESS_FIGURE_GAP_DP.dp))
        Text(
            text = progress.percent,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = TrailStatsLayout.PERCENT_SP.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            ),
            maxLines = 1
        )
    }
}

@Composable
private fun StatsLines(lines: List<TrailStatsPresentation.Line>, sizeSp: Float) {
    if (lines.isEmpty()) return
    Spacer(modifier = GlanceModifier.height(TrailStatsLayout.LINES_TOP_SPACING_DP.dp))
    lines.forEachIndexed { index, line ->
        if (index > 0) Spacer(modifier = GlanceModifier.height(TrailStatsLayout.LINE_SPACING_DP.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlyphImage(icon = iconForLine(line.glyph))
            Spacer(modifier = GlanceModifier.width(TrailStatsLayout.GLYPH_SPACING_DP.dp))
            Text(
                text = line.text,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = sizeSp.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun StatsGrid(metrics: List<FormattedTrailWidgetMetric>, layout: TrailStatsLayout, isProminent: Boolean) {
    val columns = layout.gridColumns.coerceAtLeast(1)
    val rows = metrics.chunked(columns)
    rows.forEachIndexed { rowIndex, row ->
        if (rowIndex > 0) {
            val spacing = if (isProminent) {
                TrailStatsLayout.PROMINENT_GRID_ROW_SPACING_DP
            } else {
                TrailStatsLayout.GRID_ROW_SPACING_DP
            }
            Spacer(modifier = GlanceModifier.height(spacing.dp))
        }
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            for (column in 0 until columns) {
                val metric = row.getOrNull(column)
                Column(modifier = GlanceModifier.defaultWeight()) {
                    if (metric != null) {
                        Text(
                            text = metric.value,
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurface,
                                fontSize = layout.gridValueSp.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                        Text(
                            text = metric.spokenLabel,
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = layout.gridLabelSp.sp
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsProfileImage(profile: TrailStatsProfile, tintArgb: Int, heightDp: Float) {
    val density = LocalContext.current.resources.displayMetrics.density
    val widthDp = LocalSize.current.width.value - 2 * TrailStatsLayout.MARGIN_DP
    val bitmap = TrailStatsBitmapRenderer.renderProfile(
        profile = profile,
        tintColorArgb = tintArgb,
        widthPx = (widthDp * density).roundToInt(),
        heightPx = (heightDp * density).roundToInt(),
        density = density
    )
    Image(
        provider = ImageProvider(bitmap),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = GlanceModifier.fillMaxWidth().height(heightDp.dp)
    )
}

/**
 * The panel: a tonal field the launcher tints with the theme's surface variant, and the trail's
 * line over it. See [TrailStatsBitmapRenderer] for why the field is a mask.
 */
@Composable
private fun StatsPanelBox(panel: StatsPanel) {
    val density = LocalContext.current.resources.displayMetrics.density
    val layout = panel.layout
    val map = panel.subject.map
    val widthPx = (layout.panelWidthDp * density).roundToInt()
    val heightPx = (layout.panelHeightDp * density).roundToInt()
    val field = TrailStatsBitmapRenderer.renderPanelField(
        widthPx = widthPx,
        heightPx = heightPx,
        innerCornerRadiusPx = if (layout.isLarge) TrailStatsLayout.PANEL_INNER_CORNER_DP * density else 0f
    )
    val line = map.renderLine(layout, density, widthPx, heightPx)
    Box(modifier = GlanceModifier.width(layout.panelWidthDp.dp).fillMaxHeight()) {
        Image(
            provider = ImageProvider(field),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            colorFilter = ColorFilter.tint(GlanceTheme.colors.surfaceVariant),
            modifier = GlanceModifier.fillMaxSize()
        )
        Image(
            provider = ImageProvider(line),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier.fillMaxSize()
        )
        val temperature = panel.temperature
        val weatherSp = layout.weatherSp
        if (temperature != null && weatherSp != null) {
            Box(modifier = GlanceModifier.padding(TrailStatsLayout.WEATHER_INSET_DP.dp)) {
                Text(
                    text = temperature,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = weatherSp.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1,
                    modifier = GlanceModifier
                        .background(GlanceTheme.colors.widgetBackground)
                        .cornerRadius(TrailStatsLayout.WEATHER_CORNER_DP.dp)
                        .padding(
                            horizontal = TrailStatsLayout.WEATHER_PADDING_H_DP.dp,
                            vertical = TrailStatsLayout.WEATHER_PADDING_V_DP.dp
                        )
                )
            }
        }
    }
}

internal fun iconForLine(glyph: TrailStatsPresentation.LineGlyph): Int = when (glyph) {
    TrailStatsPresentation.LineGlyph.CLIMB -> OpenHikesIcons.TrendingUp
    TrailStatsPresentation.LineGlyph.HEIGHTS -> OpenHikesIcons.Landscape
    TrailStatsPresentation.LineGlyph.DISTANCE -> OpenHikesIcons.DirectionsWalk
}

internal fun Context.isNightMode(): Boolean =
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
