package app.openhikes.feature.walks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareMapPoster
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRect
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareScrim
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.model.fitFactor
import app.openhikes.core.ui.format.uppercaseForLabel
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

private const val HALF_FACTOR = 2.0
private const val STATS_COLUMNS = 2
private const val MAX_FIT_PASSES = 3

internal data class WidgetMetricFitSpec(
    val widget: WalkShareWidget,
    val figures: WalkShareFigures,
    val layout: WalkShareLayout,
    val distanceUnit: DistanceUnit,
    val canvasSize: WalkShareSize,
    val zoneId: ZoneId
)

private data class StatsTextStyles(val title: TextStyle, val label: TextStyle, val value: TextStyle)

private data class StatsMeasureInputs(
    val title: String,
    val rows: List<Pair<WalkShareStat, String>>,
    val captions: Map<WalkShareStat, String>,
    val style: WalkShareBoxStyle,
    val locale: Locale
)

/**
 * Caps [requestedMetricDp] so the rendered widget box fits wholly inside [spec]'s usable card area
 * (full width and height above the wordmark band), matching [WalkShareStatsCanvasPainter] and
 * [WalkShareCardRenderer].
 */
@Composable
internal fun rememberFittedWidgetMetricDp(spec: WidgetMetricFitSpec, requestedMetricDp: Float): Float {
    if (requestedMetricDp <= 0f || spec.canvasSize.width <= 0.0 || spec.canvasSize.height <= 0.0) {
        return requestedMetricDp
    }
    return when (spec.widget) {
        WalkShareWidget.ROUTE -> fittedRouteMetricDp(spec.layout.routeStyle, requestedMetricDp, spec.canvasSize)
        WalkShareWidget.STATS -> {
            val density = LocalDensity.current
            val locale = LocalLocale.current.platformLocale
            val resources = LocalResources.current
            val textMeasurer = rememberTextMeasurer()
            val rows = remember(spec.figures, spec.layout.shownStats, spec.distanceUnit, locale, spec.zoneId) {
                WalkShareFormatting.printedRows(
                    spec.figures,
                    spec.layout.shownStats,
                    spec.distanceUnit,
                    locale,
                    spec.zoneId
                )
            }
            val captions = remember(resources, spec.layout.shownStats) {
                spec.layout.shownStats.associateWith { stat ->
                    resources.getString(WalkShareFormatting.captionRes(stat))
                }
            }
            val inputs = StatsMeasureInputs(spec.figures.title, rows, captions, spec.layout.statsStyle, locale)
            remember(inputs, requestedMetricDp, spec.canvasSize, density) {
                fitStatsMetricDp(textMeasurer, inputs, requestedMetricDp, spec.canvasSize, density)
            }
        }
    }
}

private fun fittedRouteMetricDp(style: WalkShareBoxStyle, requestedMetricDp: Float, canvasSize: WalkShareSize): Float {
    val paddingBase = if (style == WalkShareBoxStyle.CARD) {
        WalkShareCardMetrics.CARD_PADDING
    } else {
        WalkShareCardMetrics.BARE_PADDING
    }
    val totalSide = ((WalkShareCardMetrics.NATURAL_ROUTE_SIDE + paddingBase * 2f) * requestedMetricDp).toDouble()
    val fit = WalkShareLayout.fitFactor(WalkShareSize(width = totalSide, height = totalSide), canvasSize)
    return requestedMetricDp * fit.toFloat()
}

private fun fitStatsMetricDp(
    textMeasurer: TextMeasurer,
    inputs: StatsMeasureInputs,
    requestedMetricDp: Float,
    canvasSize: WalkShareSize,
    density: Density
): Float {
    var metric = requestedMetricDp
    repeat(MAX_FIT_PASSES) {
        val measured = measureStatsBoxDp(textMeasurer, inputs, metric, density)
        val fit = WalkShareLayout.fitFactor(measured, canvasSize)
        if (fit >= 1.0) return metric
        metric *= fit.toFloat()
    }
    return metric
}

private fun measureStatsBoxDp(
    textMeasurer: TextMeasurer,
    inputs: StatsMeasureInputs,
    metricDp: Float,
    density: Density
): WalkShareSize {
    val styles = buildStatsTextStyles(metricDp, density, textShadow = null)
    val maxTitlePx = with(density) { (WalkShareCardMetrics.STATS_TITLE_MAX_WIDTH * metricDp).dp.roundToPx() }
        .coerceAtLeast(1)
    val titleSize = textMeasurer.measure(
        text = inputs.title,
        style = styles.title,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        constraints = Constraints(maxWidth = maxTitlePx)
    ).size
    val labelGapPx = with(density) { (WalkShareCardMetrics.STATS_LABEL_SPACING * metricDp).dp.roundToPx() }
    val colGapPx = with(density) { (WalkShareCardMetrics.STATS_COLUMN_SPACING * metricDp).dp.roundToPx() }
    val rowGapPx = with(density) { (WalkShareCardMetrics.STATS_ROW_SPACING * metricDp).dp.roundToPx() }
    val sectionGapPx = with(density) { (WalkShareCardMetrics.STATS_SECTION_SPACING * metricDp).dp.roundToPx() }

    val pairs = inputs.rows.chunked(STATS_COLUMNS)
    var gridWidthPx = 0
    var gridHeightPx = 0
    for (pair in pairs) {
        var rowWidthPx = 0
        var rowHeightPx = 0
        for ((index, entry) in pair.withIndex()) {
            val caption = (inputs.captions[entry.first] ?: entry.first.rawValue).uppercaseForLabel(inputs.locale)
            val labelSize = textMeasurer.measure(caption, style = styles.label, maxLines = 1, softWrap = false).size
            val valueSize = textMeasurer.measure(entry.second, style = styles.value, maxLines = 1, softWrap = false)
                .size
            if (index > 0) rowWidthPx += colGapPx
            rowWidthPx += maxOf(labelSize.width, valueSize.width)
            rowHeightPx = maxOf(rowHeightPx, labelSize.height + labelGapPx + valueSize.height)
        }
        gridWidthPx = maxOf(gridWidthPx, rowWidthPx)
        gridHeightPx += rowHeightPx
    }
    if (pairs.size > 1) gridHeightPx += (pairs.size - 1) * rowGapPx

    val paddingBase = if (inputs.style == WalkShareBoxStyle.CARD) {
        WalkShareCardMetrics.CARD_PADDING
    } else {
        WalkShareCardMetrics.BARE_PADDING
    }
    val paddingPx = with(density) { (paddingBase * metricDp).dp.roundToPx() }
    val totalWidthPx = maxOf(titleSize.width, gridWidthPx) + paddingPx * 2
    val contentHeightPx = if (pairs.isEmpty()) titleSize.height else titleSize.height + sectionGapPx + gridHeightPx
    val totalHeightPx = contentHeightPx + paddingPx * 2
    return WalkShareSize(
        width = totalWidthPx / density.density.toDouble(),
        height = totalHeightPx / density.density.toDouble()
    )
}

private fun buildStatsTextStyles(metricDp: Float, density: Density, textShadow: Shadow?): StatsTextStyles =
    StatsTextStyles(
        title = TextStyle(
            color = Color.White,
            fontSize = with(density) { (WalkShareCardMetrics.STATS_TITLE_SIZE * metricDp).dp.toSp() },
            fontWeight = FontWeight.SemiBold,
            shadow = textShadow
        ),
        label = TextStyle(
            color = Color.White.copy(alpha = WalkShareCardMetrics.STATS_LABEL_OPACITY),
            fontSize = with(density) { (WalkShareCardMetrics.STATS_LABEL_SIZE * metricDp).dp.toSp() },
            fontWeight = FontWeight.SemiBold,
            letterSpacing = with(density) { (WalkShareCardMetrics.STATS_LABEL_TRACKING * metricDp).dp.toSp() },
            shadow = textShadow
        ),
        value = TextStyle(
            color = Color.White,
            fontSize = with(density) { (WalkShareCardMetrics.STATS_VALUE_SIZE * metricDp).dp.toSp() },
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.SansSerif,
            fontFeatureSettings = "tnum",
            shadow = textShadow
        )
    )

/**
 * Background photograph framed inside [canvasSize] (in dp) by [frame].
 */
@Composable
internal fun WalkSharePhotoLayer(
    photo: ImageBitmap,
    photoSize: WalkShareSize,
    frame: WalkSharePhotoFrame,
    canvasSize: WalkShareSize,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val clamped = frame.clamped(image = photoSize, canvas = canvasSize)
    val drawn = clamped.drawnSize(image = photoSize, canvas = canvasSize)
    val leftDp = (canvasSize.width - drawn.width) / HALF_FACTOR + clamped.offset.dx * canvasSize.width
    val topDp = (canvasSize.height - drawn.height) / HALF_FACTOR + clamped.offset.dy * canvasSize.height

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        Image(
            bitmap = photo,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .wrapContentSize(align = AbsoluteAlignment.TopLeft, unbounded = true)
                .size(width = drawn.width.dp, height = drawn.height.dp)
                .absoluteOffset {
                    IntOffset(
                        x = with(density) { leftDp.dp.toPx() }.roundToInt(),
                        y = with(density) { topDp.dp.toPx() }.roundToInt()
                    )
                }
        )
    }
}

/**
 * Hike title over a two-column grid of the selected walk metrics.
 */
@Composable
internal fun WalkShareStatsBox(
    figures: WalkShareFigures,
    shown: List<WalkShareStat>,
    style: WalkShareBoxStyle,
    distanceUnit: DistanceUnit,
    metricDp: Float,
    zoneId: ZoneId,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val locale = LocalLocale.current.platformLocale
    val rows = remember(figures, shown, distanceUnit, locale, zoneId) {
        WalkShareFormatting.printedRows(figures, shown, distanceUnit, locale, zoneId)
    }
    val textShadow = remember(style, metricDp, density) {
        if (style == WalkShareBoxStyle.BARE) {
            Shadow(
                color = Color.Black.copy(alpha = WalkShareCardMetrics.SHADOW_OPACITY),
                offset = Offset(0f, with(density) { (WalkShareCardMetrics.BARE_SHADOW_DY * metricDp).dp.toPx() }),
                blurRadius = with(density) { (WalkShareCardMetrics.BARE_SHADOW_RADIUS * metricDp).dp.toPx() }
            )
        } else {
            null
        }
    }
    val styles = buildStatsTextStyles(metricDp, density, textShadow)

    Column(
        verticalArrangement = Arrangement.spacedBy((WalkShareCardMetrics.STATS_SECTION_SPACING * metricDp).dp),
        modifier = modifier.walkShareBoxBacking(style = style, metricDp = metricDp)
    ) {
        Text(
            text = figures.title,
            style = styles.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = (WalkShareCardMetrics.STATS_TITLE_MAX_WIDTH * metricDp).dp)
        )
        StatsTwoColumnGrid(
            rows = rows,
            labelStyle = styles.label,
            valueStyle = styles.value,
            metricDp = metricDp,
            locale = locale
        )
    }
}

@Composable
private fun StatsTwoColumnGrid(
    rows: List<Pair<WalkShareStat, String>>,
    labelStyle: TextStyle,
    valueStyle: TextStyle,
    metricDp: Float,
    locale: Locale
) {
    if (rows.isEmpty()) return
    val pairs = rows.chunked(STATS_COLUMNS)
    Column(verticalArrangement = Arrangement.spacedBy((WalkShareCardMetrics.STATS_ROW_SPACING * metricDp).dp)) {
        for (pair in pairs) {
            Row(
                horizontalArrangement = Arrangement.spacedBy((WalkShareCardMetrics.STATS_COLUMN_SPACING * metricDp).dp)
            ) {
                for ((stat, value) in pair) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(
                            (WalkShareCardMetrics.STATS_LABEL_SPACING * metricDp).dp
                        )
                    ) {
                        Text(
                            text = stringResource(WalkShareFormatting.captionRes(stat)).uppercaseForLabel(locale),
                            style = labelStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = value,
                            style = valueStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * Trail outline (faint when covered stretches exist, firm otherwise) with walked stretches and its
 * start and end marks, projected into one unit square and cased so it reads on any picture. Drawn
 * by the same [WalkShareTrailPainter] as the exported picture.
 */
@Composable
internal fun WalkShareRouteBox(
    shape: WalkShareRouteShape,
    style: WalkShareBoxStyle,
    lineColor: Color,
    casingColor: Color,
    metricDp: Float,
    modifier: Modifier = Modifier
) {
    val side = (WalkShareCardMetrics.NATURAL_ROUTE_SIDE * metricDp).dp
    Box(modifier = modifier.walkShareBoxBacking(style = style, metricDp = metricDp)) {
        Canvas(modifier = Modifier.size(side)) {
            val metricPx = metricDp * density
            val inset = WalkShareCardMetrics.ROUTE_LINE_WIDTH * metricPx * WalkShareCardMetrics.ROUTE_INSET_MULTIPLIER
            val innerWidth = size.width - inset * 2f
            val innerHeight = size.height - inset * 2f
            if (innerWidth <= 0f || innerHeight <= 0f) return@Canvas
            fun placed(lines: List<List<WalkSharePoint>>) = lines.map { line ->
                line.map { WalkSharePoint(x = inset + it.x * innerWidth, y = inset + it.y * innerHeight) }
            }
            drawIntoCanvas { canvas ->
                WalkShareTrailPainter.draw(
                    canvas = canvas.nativeCanvas,
                    trail = placed(shape.trail),
                    walked = placed(shape.walked),
                    colors = WalkShareTrailColors(lineArgb = lineColor.toArgb(), casingArgb = casingColor.toArgb()),
                    stroke = WalkShareTrailStroke.Route,
                    metric = metricPx
                )
            }
        }
    }
}

/**
 * The darkening under bare figures, laid from where [statsFrame] says the figures are drawn on a
 * card of [canvasSize] dp — see [WalkShareScrim]. Read only in the draw phase, so a drag that moves
 * the figures redraws this layer and recomposes nothing.
 */
@Composable
internal fun WalkShareScrimLayer(
    statsFrame: () -> WalkShareRect?,
    canvasSize: WalkShareSize,
    modifier: Modifier = Modifier
) {
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .clearAndSetSemantics {}
            .drawBehind {
                val frame = statsFrame() ?: return@drawBehind
                val scrim = WalkShareScrim.under(frame, canvasSize)
                val stops = scrim.stops()
                if (stops.size < 2) return@drawBehind
                val top = scrim.band.minY.dp.toPx()
                val bottom = scrim.band.maxY.dp.toPx()
                val brush = Brush.verticalGradient(
                    colorStops = stops.map { it.location.toFloat() to Color.Black.copy(alpha = it.alpha.toFloat()) }
                        .toTypedArray(),
                    startY = top,
                    endY = bottom
                )
                drawRect(brush = brush, topLeft = Offset(0f, top), size = Size(size.width, bottom - top))
            }
    )
}

/**
 * What a card with no picture yet is drawn on: the hike's own color, darkening downwards, so the
 * white figures can be read on any tint.
 */
@Composable
internal fun WalkSharePlainLayer(tint: Color, modifier: Modifier = Modifier) {
    val brush = remember(tint) {
        Brush.verticalGradient(
            colors = listOf(
                Color(WalkShareMapPosterRenderer.shaded(tint.toArgb(), WalkShareMapPoster.TOP_SHADE.toFloat())),
                Color(WalkShareMapPosterRenderer.shaded(tint.toArgb(), WalkShareMapPoster.BOTTOM_SHADE.toFloat()))
            )
        )
    }
    Spacer(modifier = modifier.fillMaxSize().background(brush).clearAndSetSemantics {})
}

/**
 * Fixed OpenHikes signature pinned in the reserved bottom wordmark band.
 */
@Composable
internal fun WalkShareWordmark(unitDp: Float, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val shadow = Shadow(
        color = Color.Black.copy(alpha = WalkShareCardMetrics.WORDMARK_SHADOW_OPACITY),
        offset = Offset(0f, with(density) { (WalkShareCardMetrics.WORDMARK_SHADOW_DY * unitDp).dp.toPx() }),
        blurRadius = with(density) { (WalkShareCardMetrics.WORDMARK_SHADOW_RADIUS * unitDp).dp.toPx() }
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.clearAndSetSemantics {}
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Hiking),
            contentDescription = null,
            tint = Color.White.copy(alpha = WalkShareCardMetrics.WORDMARK_OPACITY),
            modifier = Modifier.size((WalkShareCardMetrics.WORDMARK_ICON_SIZE * unitDp).dp)
        )
        Spacer(modifier = Modifier.width((WalkShareCardMetrics.WORDMARK_ICON_SPACING * unitDp).dp))
        Text(
            text = stringResource(R.string.walk_share_wordmark),
            style = TextStyle(
                color = Color.White.copy(alpha = WalkShareCardMetrics.WORDMARK_OPACITY),
                fontSize = with(density) { (WalkShareCardMetrics.WORDMARK_TEXT_SIZE * unitDp).dp.toSp() },
                fontWeight = FontWeight.SemiBold,
                shadow = shadow
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

private fun Modifier.walkShareBoxBacking(style: WalkShareBoxStyle, metricDp: Float): Modifier = when (style) {
    WalkShareBoxStyle.CARD ->
        this
            .background(
                color = Color.Black.copy(alpha = WalkShareCardMetrics.BACKING_OPACITY),
                shape = RoundedCornerShape((WalkShareCardMetrics.CARD_CORNER_RADIUS * metricDp).dp)
            )
            .padding((WalkShareCardMetrics.CARD_PADDING * metricDp).dp)
    WalkShareBoxStyle.BARE -> this.padding((WalkShareCardMetrics.BARE_PADDING * metricDp).dp)
}
