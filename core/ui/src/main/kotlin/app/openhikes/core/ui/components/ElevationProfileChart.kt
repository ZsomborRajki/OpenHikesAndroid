package app.openhikes.core.ui.components

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.model.ElevationChartShading
import app.openhikes.core.model.ElevationSample
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.ui.R
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private val ChartPlotHeight = 184.dp
private val PlaceholderHeight = 180.dp
private val PlaceholderCornerRadius = 16.dp
private val PlaceholderIconSize = 32.dp
private val PlaceholderSpinnerSize = 28.dp
private val PlaceholderSpinnerStroke = 2.5.dp
private const val PLACEHOLDER_TINT_ALPHA = 0.12f

/** The room over the plot for the readout, at the least: large text makes the readout taller. */
private val AxisPaddingTop = 28.dp
private val AxisPaddingBottom = 8.dp
private val AxisLabelPaddingHorizontal = 4.dp
private val ReadoutCornerRadius = 10.dp
private val ReadoutElevation = 2.dp
private val ReadoutPaddingHorizontal = 8.dp
private val ReadoutPaddingVertical = 4.dp

/** The least the height axis spans, however little the trail rises. The same figure as iOS. */
private const val MINIMUM_SPAN_METERS = 100.0

/** How much of the span is left clear above the highest point and below the lowest, as on iOS. */
private const val DOMAIN_PADDING_FRACTION = 0.1
private const val AREA_TOP_ALPHA = 0.42f
private const val AREA_BOTTOM_ALPHA = 0.10f
private const val PAUSE_RULE_ALPHA = 0.40f
private const val SCRUB_RULE_ALPHA = 0.55f
private const val GRID_ALPHA = 0.22f
private const val LINE_WIDTH_DP = 2.5f
private const val MARKER_RADIUS_DP = 5.5f
private const val MARKER_HALO_RADIUS_DP = 8.0f
private const val ACCESSIBILITY_SCRUB_STEPS = 20.0
private const val PERCENT_MULTIPLIER = 100
private const val PAUSE_DASH_ON_PX = 4f
private const val PAUSE_DASH_OFF_PX = 6f
private const val SCRUB_DASH_ON_PX = 8f
private const val SCRUB_DASH_OFF_PX = 6f
private const val GRID_MIDPOINT_RATIO = 0.5f
private val GridLineRatios = floatArrayOf(0f, GRID_MIDPOINT_RATIO, 1f)

/**
 * Interactive elevation profile chart separating static plot rendering from draw-phase
 * scrub overlays so dragging or brisk tapping never recomposes the plot or parent detail card.
 *
 * With [shading], as a hike's own screen draws it while *Color By* is on, the profile is in the colours
 * the map draws the same stretches in, and the spoken position ends with what the colour under the
 * tracker stands for. Without it the profile is in the hike's colour alone.
 *
 * With [coverage], as a walk's summary draws it, the stretches the walk covered are in the hike's
 * colour and the rest in a fainter gray, and the spoken position ends with whether the walk covered
 * the point under the tracker, which the colour alone would not tell.
 */
@Composable
fun ElevationProfileChart(
    profile: RouteProfile,
    distanceUnit: DistanceUnit,
    tintHex: String,
    scrubDistanceProvider: () -> Double,
    onScrubDistance: (Double) -> Unit,
    modifier: Modifier = Modifier,
    onScrubbingChanged: (Boolean) -> Unit = {},
    coverage: ElevationChartCoverage? = null,
    shading: ElevationChartShading? = null
) {
    if (profile.samples.size <= 1) return

    val accentColor = parseHexColorOrDefault(tintHex, MaterialTheme.colorScheme.primary)
    var plotWidthPx by remember { mutableIntStateOf(0) }
    var readoutHeightPx by remember { mutableIntStateOf(0) }
    val leastPlotTopPx = with(LocalDensity.current) { AxisPaddingTop.toPx() }
    // Where the plot starts, for the profile and the marker on it: under the readout, so that it never
    // covers the marker at the trail's highest point. Read while drawing, once the readout is measured.
    val plotTopPx = { max(leastPlotTopPx, readoutHeightPx.toFloat()) }
    val domain = remember(profile) { elevationDomain(profile) }
    val shades = remember(shading, profile) { shading?.let { ElevationShades.of(it, profile) } }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ChartPlotHeight)
                .onSizeChanged { plotWidthPx = it.width }
        ) {
            ElevationProfilePlot(
                profile = profile,
                accentColor = accentColor,
                domainMin = domain.start,
                domainMax = domain.endInclusive,
                plotTopPx = plotTopPx,
                coverage = coverage,
                shades = shades,
                modifier = Modifier.fillMaxSize()
            )
            ElevationTouchAndAccessibilityOverlay(
                profile = profile,
                distanceUnit = distanceUnit,
                scrubDistanceProvider = scrubDistanceProvider,
                onScrubDistance = onScrubDistance,
                onScrubbingChanged = onScrubbingChanged,
                coverage = coverage,
                shades = shades,
                modifier = Modifier.fillMaxSize()
            )
            ElevationScrubOverlay(
                profile = profile,
                distanceUnit = distanceUnit,
                accentColor = accentColor,
                domainMin = domain.start,
                domainMax = domain.endInclusive,
                plotWidthPx = plotWidthPx,
                plotTopPx = plotTopPx,
                onReadoutHeight = { readoutHeightPx = it },
                scrubDistanceProvider = scrubDistanceProvider,
                modifier = Modifier.fillMaxSize()
            )
        }
        ElevationAxisLabels(profile = profile, distanceUnit = distanceUnit)
    }
}

/**
 * Tinted Material 3 Expressive placeholder card displayed in the elevation chart slot when a route
 * has no heights yet or while Copernicus DEM heights are being read.
 */
@Composable
fun ElevationPlaceholderCard(tintHex: String, isReading: Boolean, modifier: Modifier = Modifier) {
    val accentColor = parseHexColorOrDefault(tintHex, MaterialTheme.colorScheme.primary)
    val message = stringResource(
        if (isReading) R.string.elevation_placeholder_reading else R.string.elevation_placeholder_empty
    )
    Surface(
        shape = RoundedCornerShape(PlaceholderCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .height(PlaceholderHeight)
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.ELEVATION_PLACEHOLDER)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .background(accentColor.copy(alpha = PLACEHOLDER_TINT_ALPHA))
                .padding(horizontal = 16.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isReading) {
                    CircularProgressIndicator(
                        color = accentColor,
                        strokeWidth = PlaceholderSpinnerStroke,
                        modifier = Modifier.size(PlaceholderSpinnerSize)
                    )
                } else {
                    Icon(
                        painter = painterResource(OpenHikesIcons.TrendingUp),
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(PlaceholderIconSize)
                    )
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun ElevationProfilePlot(
    profile: RouteProfile,
    accentColor: Color,
    domainMin: Double,
    domainMax: Double,
    plotTopPx: () -> Float,
    coverage: ElevationChartCoverage?,
    shades: ElevationShades?,
    modifier: Modifier = Modifier
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = GRID_ALPHA)
    val pauseRuleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = PAUSE_RULE_ALPHA)
    val mutedColor = MaterialTheme.colorScheme.outline
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(PAUSE_DASH_ON_PX, PAUSE_DASH_OFF_PX), 0f) }
    val casingColor = MaterialTheme.colorScheme.onSurface
    val bands = remember(coverage, profile) { coverage?.bands(profile.totalDistanceMeters) }

    Canvas(modifier = modifier) {
        val topPad = plotTopPx()
        val bottomPad = AxisPaddingBottom.toPx()
        val plotHeight = (size.height - topPad - bottomPad).coerceAtLeast(1f)
        val totalDistance = profile.totalDistanceMeters.coerceAtLeast(1.0)
        val elevSpan = (domainMax - domainMin).coerceAtLeast(1.0)

        for (ratio in GridLineRatios) {
            val y = topPad + plotHeight * ratio
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        val geometry = PlotGeometry(size.width, topPad, plotHeight, totalDistance, domainMin, elevSpan)
        val (linePath, areaPath) = buildElevationPaths(samples = profile.samples, geometry = geometry)
        val baseY = topPad + plotHeight
        val lineStroke = Stroke(width = LINE_WIDTH_DP.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val accentArea = Brush.verticalGradient(
            listOf(accentColor.copy(alpha = AREA_TOP_ALPHA), accentColor.copy(alpha = AREA_BOTTOM_ALPHA)),
            startY = topPad,
            endY = baseY
        )

        val shape = ElevationShape(linePath = linePath, areaPath = areaPath, lineStroke = lineStroke)
        when {
            bands != null -> drawCoverageBands(
                bands = bands,
                shape = shape,
                covered = ElevationShapeColors(line = accentColor, area = accentArea),
                leftOut = ElevationShapeColors.muted(mutedColor)
            )
            shades != null ->
                drawShadeBands(bands = shades.bands, shape = shape, tint = accentColor, casing = casingColor)
            else -> {
                drawPath(areaPath, accentArea)
                drawPath(path = linePath, color = accentColor, style = lineStroke)
            }
        }

        for (pauseDist in profile.pauseDistances) {
            val x = ((pauseDist / totalDistance).toFloat().coerceIn(0f, 1f)) * size.width
            drawLine(pauseRuleColor, Offset(x, topPad), Offset(x, baseY), 1.dp.toPx(), pathEffect = dashEffect)
        }
    }
}

private data class PlotGeometry(
    val width: Float,
    val topPad: Float,
    val plotHeight: Float,
    val totalDistance: Double,
    val domainMin: Double,
    val elevSpan: Double
)

private fun buildElevationPaths(samples: List<ElevationSample>, geometry: PlotGeometry): Pair<Path, Path> {
    val linePath = Path()
    val areaPath = Path()
    val baseY = geometry.topPad + geometry.plotHeight
    samples.forEachIndexed { index, sample ->
        val xFraction = (sample.distanceMeters / geometry.totalDistance).toFloat().coerceIn(0f, 1f)
        val x = xFraction * geometry.width
        val yNorm = ((sample.elevationMeters - geometry.domainMin) / geometry.elevSpan).toFloat().coerceIn(0f, 1f)
        val y = geometry.topPad + geometry.plotHeight * (1f - yNorm)
        if (index == 0) {
            linePath.moveTo(x, y)
            areaPath.moveTo(x, baseY)
            areaPath.lineTo(x, y)
        } else {
            linePath.lineTo(x, y)
            areaPath.lineTo(x, y)
        }
        if (index == samples.lastIndex) {
            areaPath.lineTo(x, baseY)
            areaPath.close()
        }
    }
    return linePath to areaPath
}

@Composable
private fun ElevationTouchAndAccessibilityOverlay(
    profile: RouteProfile,
    distanceUnit: DistanceUnit,
    scrubDistanceProvider: () -> Double,
    onScrubDistance: (Double) -> Unit,
    onScrubbingChanged: (Boolean) -> Unit,
    coverage: ElevationChartCoverage?,
    shades: ElevationShades?,
    modifier: Modifier = Modifier
) {
    val resources = LocalResources.current
    val currentOnScrubDistance by rememberUpdatedState(onScrubDistance)
    val currentOnScrubbingChanged by rememberUpdatedState(onScrubbingChanged)
    val totalDistance = profile.totalDistanceMeters.coerceAtLeast(0.0)
    val chartLabel = stringResource(R.string.elevation_chart_content_description)
    val forwardLabel = stringResource(R.string.elevation_chart_step_forward)
    val backwardLabel = stringResource(R.string.elevation_chart_step_backward)
    val noDataText = stringResource(R.string.elevation_chart_no_data)
    val accessibilityActions = remember(forwardLabel, backwardLabel, totalDistance, scrubDistanceProvider) {
        buildScrubAccessibilityActions(
            forwardLabel = forwardLabel,
            backwardLabel = backwardLabel,
            totalDistance = totalDistance,
            scrubDistanceProvider = scrubDistanceProvider,
            onScrubDistance = { currentOnScrubDistance(it) }
        )
    }

    Box(
        modifier = modifier
            .scrubPointerInput(
                profile = profile,
                totalDistance = totalDistance,
                onScrubbingChanged = { currentOnScrubbingChanged(it) },
                onScrubDistance = { currentOnScrubDistance(it) }
            )
            .semantics {
                contentDescription = chartLabel
                stateDescription = formatSpokenPosition(
                    resources = resources,
                    sample = profile.sampleAt(scrubDistanceProvider().coerceIn(0.0, totalDistance)),
                    profile = profile,
                    distanceUnit = distanceUnit,
                    noDataText = noDataText,
                    coverage = coverage,
                    shades = shades
                )
                customActions = accessibilityActions
            }
            .testTag(OpenHikesTestTags.ELEVATION_CHART)
    )
}

private class ScrubGestureState(val startX: Float, val startY: Float) {
    var isHorizontalScrub = false
    var yieldedToVertical = false
}

private class ScrubCallbacks(val onScrubbingChanged: (Boolean) -> Unit, val onScrubDistance: (Double) -> Unit)

private fun Modifier.scrubPointerInput(
    profile: RouteProfile,
    totalDistance: Double,
    onScrubbingChanged: (Boolean) -> Unit,
    onScrubDistance: (Double) -> Unit
): Modifier = pointerInput(profile) {
    val touchSlop = viewConfiguration.touchSlop
    val callbacks = ScrubCallbacks(onScrubbingChanged, onScrubDistance)
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val state = ScrubGestureState(startX = down.position.x, startY = down.position.y)
        trackScrubPointer(
            pointerId = down.id,
            touchSlop = touchSlop,
            state = state,
            totalDistance = totalDistance,
            callbacks = callbacks
        )
        if (state.isHorizontalScrub) {
            onScrubbingChanged(false)
        }
    }
}

private suspend fun AwaitPointerEventScope.trackScrubPointer(
    pointerId: PointerId,
    touchSlop: Float,
    state: ScrubGestureState,
    totalDistance: Double,
    callbacks: ScrubCallbacks
) {
    var keepTracking = true
    while (keepTracking) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == pointerId }
        keepTracking = change != null &&
            processScrubChange(
                change = change,
                widthPx = size.width,
                touchSlop = touchSlop,
                state = state,
                totalDistance = totalDistance,
                callbacks = callbacks
            )
    }
}

@Suppress("LongParameterList")
private fun processScrubChange(
    change: PointerInputChange,
    widthPx: Int,
    touchSlop: Float,
    state: ScrubGestureState,
    totalDistance: Double,
    callbacks: ScrubCallbacks
): Boolean = when {
    !change.pressed -> {
        if (!state.isHorizontalScrub && !state.yieldedToVertical && !change.isConsumed) {
            change.consume()
            callbacks.onScrubDistance(distanceForOffset(change.position.x, widthPx, totalDistance))
        }
        false
    }
    change.isConsumed -> {
        state.yieldedToVertical = true
        false
    }
    state.isHorizontalScrub -> {
        change.consume()
        callbacks.onScrubDistance(distanceForOffset(change.position.x, widthPx, totalDistance))
        true
    }
    else -> {
        val dx = abs(change.position.x - state.startX)
        val dy = abs(change.position.y - state.startY)
        when {
            dx >= touchSlop && dx >= dy -> {
                state.isHorizontalScrub = true
                change.consume()
                callbacks.onScrubbingChanged(true)
                callbacks.onScrubDistance(distanceForOffset(change.position.x, widthPx, totalDistance))
                true
            }
            dy >= touchSlop && dy > dx -> {
                state.yieldedToVertical = true
                false
            }
            else -> true
        }
    }
}

private fun buildScrubAccessibilityActions(
    forwardLabel: String,
    backwardLabel: String,
    totalDistance: Double,
    scrubDistanceProvider: () -> Double,
    onScrubDistance: (Double) -> Unit
): List<CustomAccessibilityAction> = listOf(
    CustomAccessibilityAction(forwardLabel) {
        val step = totalDistance / ACCESSIBILITY_SCRUB_STEPS
        val next = (scrubDistanceProvider() + step).coerceIn(0.0, totalDistance)
        if (next != scrubDistanceProvider()) {
            onScrubDistance(next)
            true
        } else {
            false
        }
    },
    CustomAccessibilityAction(backwardLabel) {
        val step = totalDistance / ACCESSIBILITY_SCRUB_STEPS
        val next = (scrubDistanceProvider() - step).coerceIn(0.0, totalDistance)
        if (next != scrubDistanceProvider()) {
            onScrubDistance(next)
            true
        } else {
            false
        }
    }
)

@Composable
private fun ElevationScrubOverlay(
    profile: RouteProfile,
    distanceUnit: DistanceUnit,
    accentColor: Color,
    domainMin: Double,
    domainMax: Double,
    plotWidthPx: Int,
    plotTopPx: () -> Float,
    onReadoutHeight: (Int) -> Unit,
    scrubDistanceProvider: () -> Double,
    modifier: Modifier = Modifier
) {
    val ruleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = SCRUB_RULE_ALPHA)
    val scrubDash = remember { PathEffect.dashPathEffect(floatArrayOf(SCRUB_DASH_ON_PX, SCRUB_DASH_OFF_PX), 0f) }

    // Own graphics layer: the moving cursor and the readout re-record only this layer, never the
    // chart's static plot, even when the readout's width changes.
    Box(modifier = modifier.graphicsLayer {}) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val topPad = plotTopPx()
            val bottomPad = AxisPaddingBottom.toPx()
            val plotHeight = (size.height - topPad - bottomPad).coerceAtLeast(1f)
            val totalDistance = profile.totalDistanceMeters.coerceAtLeast(1.0)
            val elevSpan = (domainMax - domainMin).coerceAtLeast(1.0)
            val sample = profile.sampleAt(scrubDistanceProvider()) ?: return@Canvas
            val x = ((sample.distanceMeters / totalDistance).toFloat().coerceIn(0f, 1f)) * size.width
            val yNorm = ((sample.elevationMeters - domainMin) / elevSpan).toFloat().coerceIn(0f, 1f)
            val y = topPad + plotHeight * (1f - yNorm)

            drawLine(
                color = ruleColor,
                start = Offset(x, topPad),
                end = Offset(x, topPad + plotHeight),
                strokeWidth = 1.5.dp.toPx(),
                pathEffect = scrubDash
            )
            drawCircle(color = Color.White, radius = MARKER_HALO_RADIUS_DP.dp.toPx(), center = Offset(x, y))
            drawCircle(color = accentColor, radius = MARKER_RADIUS_DP.dp.toPx(), center = Offset(x, y))
        }

        ElevationReadoutBadge(
            profile = profile,
            distanceUnit = distanceUnit,
            plotWidthPx = plotWidthPx,
            scrubDistanceProvider = scrubDistanceProvider,
            modifier = Modifier
                .align(Alignment.TopStart)
                .onSizeChanged { onReadoutHeight(it.height) }
        )
    }
}

@Composable
private fun ElevationReadoutBadge(
    profile: RouteProfile,
    distanceUnit: DistanceUnit,
    plotWidthPx: Int,
    scrubDistanceProvider: () -> Double,
    modifier: Modifier = Modifier
) {
    var badgeWidthPx by remember { mutableIntStateOf(0) }
    val totalDistance = profile.totalDistanceMeters.coerceAtLeast(1.0)
    val readoutTextState = remember(profile, distanceUnit, scrubDistanceProvider) {
        derivedStateOf {
            val sample = profile.sampleAt(scrubDistanceProvider()) ?: return@derivedStateOf ""
            "${HikeMetricsFormatter.formatElevation(sample.elevationMeters, distanceUnit)} · " +
                HikeMetricsFormatter.formatDistance(sample.distanceMeters, distanceUnit)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(ReadoutCornerRadius),
        shadowElevation = ReadoutElevation,
        modifier = modifier
            .onSizeChanged { badgeWidthPx = it.width }
            .offset {
                val sample = profile.sampleAt(scrubDistanceProvider())
                val fraction = if (sample != null) {
                    (sample.distanceMeters / totalDistance).toFloat().coerceIn(0f, 1f)
                } else {
                    0f
                }
                val maxX = (plotWidthPx - badgeWidthPx).coerceAtLeast(0)
                val targetX = (plotWidthPx * fraction - badgeWidthPx / 2f).roundToInt().coerceIn(0, maxX)
                IntOffset(x = targetX, y = 0)
            }
            .testTag(OpenHikesTestTags.ELEVATION_READOUT)
    ) {
        Text(
            text = readoutTextState.value,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = ReadoutPaddingHorizontal, vertical = ReadoutPaddingVertical)
        )
    }
}

/**
 * The trail's start and end, and between them the lowest and the highest it reaches: the heights the
 * statistics and the widgets give, never the ends of the axis, which has a margin beyond them.
 */
@Composable
private fun ElevationAxisLabels(profile: RouteProfile, distanceUnit: DistanceUnit) {
    val lowest = profile.elevation.lowMeters
    val highest = profile.elevation.highMeters
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AxisLabelPaddingHorizontal),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = HikeMetricsFormatter.formatDistance(0.0, distanceUnit),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (lowest != null && highest != null) {
            Text(
                text = "${HikeMetricsFormatter.formatElevation(lowest, distanceUnit)} – " +
                    HikeMetricsFormatter.formatElevation(highest, distanceUnit),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = HikeMetricsFormatter.formatDistance(profile.totalDistanceMeters, distanceUnit),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * What the tracker is standing on, as the readout says it: elevation, then how far along the trail.
 * On a walk's graph ([coverage]) it ends with whether the walk covered that point, which the graph
 * otherwise says in colour alone, and on one in the map's colours with what the colour there stands
 * for ([shades]).
 */
@Suppress("LongParameterList")
private fun formatSpokenPosition(
    resources: Resources,
    sample: ElevationSample?,
    profile: RouteProfile,
    distanceUnit: DistanceUnit,
    noDataText: String,
    coverage: ElevationChartCoverage?,
    shades: ElevationShades?
): String {
    if (sample == null) return noDataText
    val elevation = HikeMetricsFormatter.formatSpokenElevation(sample.elevationMeters, distanceUnit)
    val distance = HikeMetricsFormatter.formatSpokenDistance(sample.distanceMeters, distanceUnit)
    val fraction = profile.fractionComplete(sample.distanceMeters) ?: 0.0
    val percent = (fraction * PERCENT_MULTIPLIER).roundToInt()
    val position = resources.getString(R.string.elevation_chart_state_description, elevation, distance, percent)
    val shade = shades?.wordsAt(resources, fraction)
    return when {
        coverage != null -> spokenWithCoverage(resources, position, coverage, sample.distanceMeters)
        shade != null -> resources.getString(R.string.elevation_chart_state_with_coverage, position, shade)
        else -> position
    }
}

private fun distanceForOffset(xPx: Float, widthPx: Int, totalDistanceMeters: Double): Double {
    if (widthPx <= 0 || totalDistanceMeters <= 0.0) return 0.0
    val ratio = (xPx / widthPx.toFloat()).coerceIn(0f, 1f)
    return ratio * totalDistanceMeters
}

/**
 * The heights the plot spans, by the same rule as iOS, so a trail has the same shape in both apps:
 * the ones the trail reaches and a margin either side, whatever the trail's length and the plot's
 * width.
 *
 * A level trail must not fill the plot: thirty meters of rise drawn to the full height is a mountain
 * range, most of it noise in the heights. So the span is never less than [MINIMUM_SPAN_METERS],
 * centered on the trail.
 */
internal fun elevationDomain(profile: RouteProfile): ClosedFloatingPointRange<Double> {
    val range = profile.elevationRange ?: return 0.0..1.0
    val span = max(range.endInclusive - range.start, MINIMUM_SPAN_METERS)
    val padding = span * DOMAIN_PADDING_FRACTION
    val middle = (range.start + range.endInclusive) / 2.0
    return (middle - span / 2.0 - padding)..(middle + span / 2.0 + padding)
}
