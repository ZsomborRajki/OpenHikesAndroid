package app.openhikes.feature.walks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareRouteShape
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

private const val HALF_FACTOR = 2.0
private const val STATS_COLUMNS = 2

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
                .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                .size(width = drawn.width.dp, height = drawn.height.dp)
                .offset {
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
    val titleStyle = TextStyle(
        color = Color.White,
        fontSize = with(density) { (WalkShareCardMetrics.STATS_TITLE_SIZE * metricDp).dp.toSp() },
        fontWeight = FontWeight.SemiBold,
        shadow = textShadow
    )
    val labelStyle = TextStyle(
        color = Color.White.copy(alpha = WalkShareCardMetrics.STATS_LABEL_OPACITY),
        fontSize = with(density) { (WalkShareCardMetrics.STATS_LABEL_SIZE * metricDp).dp.toSp() },
        fontWeight = FontWeight.SemiBold,
        letterSpacing = with(density) { (WalkShareCardMetrics.STATS_LABEL_TRACKING * metricDp).dp.toSp() },
        shadow = textShadow
    )
    val valueStyle = TextStyle(
        color = Color.White,
        fontSize = with(density) { (WalkShareCardMetrics.STATS_VALUE_SIZE * metricDp).dp.toSp() },
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.SansSerif,
        fontFeatureSettings = "tnum",
        shadow = textShadow
    )

    Column(
        verticalArrangement = Arrangement.spacedBy((WalkShareCardMetrics.STATS_SECTION_SPACING * metricDp).dp),
        modifier = modifier.walkShareBoxBacking(style = style, metricDp = metricDp)
    ) {
        Text(
            text = figures.title,
            style = titleStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = (WalkShareCardMetrics.STATS_TITLE_MAX_WIDTH * metricDp).dp)
        )
        StatsTwoColumnGrid(
            rows = rows,
            labelStyle = labelStyle,
            valueStyle = valueStyle,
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
                            text = stringResource(WalkShareFormatting.captionRes(stat)).uppercase(locale),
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
 * Trail outline (faint when covered stretches exist, solid otherwise) with walked stretches and
 * start dot projected into one unit square.
 */
@Composable
internal fun WalkShareRouteBox(
    shape: WalkShareRouteShape,
    style: WalkShareBoxStyle,
    color: Color,
    metricDp: Float,
    modifier: Modifier = Modifier
) {
    val side = (WalkShareCardMetrics.NATURAL_ROUTE_SIDE * metricDp).dp
    Box(modifier = modifier.walkShareBoxBacking(style = style, metricDp = metricDp)) {
        Canvas(modifier = Modifier.size(side)) {
            drawRouteOverlay(
                shape = shape,
                color = color,
                metricDp = metricDp,
                drawBareShadow = style == WalkShareBoxStyle.BARE
            )
        }
    }
}

private fun DrawScope.drawRouteOverlay(
    shape: WalkShareRouteShape,
    color: Color,
    metricDp: Float,
    drawBareShadow: Boolean
) {
    val linePx = (WalkShareCardMetrics.ROUTE_LINE_WIDTH * metricDp).dp.toPx()
    val inset = linePx * WalkShareCardMetrics.ROUTE_INSET_MULTIPLIER
    val innerWidth = size.width - inset * 2f
    val innerHeight = size.height - inset * 2f
    if (innerWidth <= 0f || innerHeight <= 0f) return

    val walkedAnything = shape.walked.isNotEmpty()
    val trailPath = buildComposePath(shape.trail, inset, innerWidth, innerHeight)
    val outlineStroke = Stroke(
        width = if (walkedAnything) linePx * WalkShareCardMetrics.ROUTE_OUTLINE_WIDTH_SHARE else linePx,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round
    )
    val walkedStroke = Stroke(width = linePx, cap = StrokeCap.Round, join = StrokeJoin.Round)

    if (drawBareShadow) {
        val shadowOffsetY = (WalkShareCardMetrics.BARE_SHADOW_DY * metricDp).dp.toPx()
        val shadowColor = Color.Black.copy(alpha = WalkShareCardMetrics.SHADOW_OPACITY * 0.5f)
        val shadowTrail = buildComposePath(shape.trail, inset, innerWidth, innerHeight, offsetY = shadowOffsetY)
        drawPath(path = shadowTrail, color = shadowColor, style = outlineStroke)
        for (stretch in shape.walked) {
            val shadowStretch =
                buildComposePath(listOf(stretch), inset, innerWidth, innerHeight, offsetY = shadowOffsetY)
            drawPath(path = shadowStretch, color = shadowColor, style = walkedStroke)
        }
    }

    drawPath(
        path = trailPath,
        color = color.copy(alpha = if (walkedAnything) WalkShareCardMetrics.ROUTE_OUTLINE_OPACITY else 1f),
        style = outlineStroke
    )
    for (stretch in shape.walked) {
        val stretchPath = buildComposePath(listOf(stretch), inset, innerWidth, innerHeight)
        drawPath(path = stretchPath, color = color, style = walkedStroke)
    }

    shape.trail.firstOrNull()?.firstOrNull()?.let { start ->
        val center = Offset(
            x = inset + start.x.toFloat() * innerWidth,
            y = inset + start.y.toFloat() * innerHeight
        )
        val radius = linePx * WalkShareCardMetrics.START_DOT_SHARE
        drawCircle(color = color, radius = radius, center = center)
        drawCircle(
            color = Color.Black.copy(alpha = WalkShareCardMetrics.START_RING_OPACITY),
            radius = radius,
            center = center,
            style = Stroke(width = linePx * WalkShareCardMetrics.START_RING_SHARE)
        )
    }
}

private fun buildComposePath(
    lines: List<List<WalkSharePoint>>,
    inset: Float,
    innerWidth: Float,
    innerHeight: Float,
    offsetY: Float = 0f
): Path = Path().apply {
    for (line in lines) {
        if (line.size < 2) continue
        val first = line.first()
        moveTo(inset + first.x.toFloat() * innerWidth, inset + first.y.toFloat() * innerHeight + offsetY)
        for (index in 1 until line.size) {
            val pt = line[index]
            lineTo(inset + pt.x.toFloat() * innerWidth, inset + pt.y.toFloat() * innerHeight + offsetY)
        }
    }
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
