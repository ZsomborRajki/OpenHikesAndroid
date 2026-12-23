package app.openhikes.core.ui.components

import android.content.res.Resources
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.ElevationChartShade
import app.openhikes.core.model.ElevationChartShading
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.RouteSteepness
import app.openhikes.core.model.TrailDifficulty
import app.openhikes.core.ui.R
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import kotlin.math.roundToInt

/** Faint, so the line over it is what is read. The same figure as iOS. */
private const val SHADED_AREA_ALPHA = 0.3f

/**
 * The line's casing. The scale ends in burgundy and near-black, which a dark sheet swallows, and
 * begins in a yellow a light one does. The same figures as iOS.
 */
private const val CASING_ALPHA = 0.3f
private val CasingWidth = 4.5.dp

/** A graph's [bands] in the map's colours, and the [coloring] that says what those stand for. */
internal class ElevationShades(private val coloring: RouteColoring, val bands: List<ElevationChartShade.Band>) {
    fun wordsAt(resources: Resources, fraction: Double): String? =
        shadeWords(resources, coloring, ElevationChartShade.shadeAt(bands, fraction))

    companion object {
        /** `null` where [shading] has nothing to colour the graph of [profile] in. */
        fun of(shading: ElevationChartShading, profile: RouteProfile): ElevationShades? =
            ElevationChartShade.bands(shading.shades, profile.totalDistanceMeters)
                .takeIf { it.isNotEmpty() }
                ?.let { ElevationShades(shading.coloring, it) }
    }
}

/**
 * Draws the profile in [bands], each in its shade or, where nothing was measured, in the hike's own
 * [tint]. Each band is one colour from edge to edge, so two that meet do not blend. The whole line lies
 * over a casing in [casing].
 *
 * Drawn once per colour, through all of its columns together, and not once per band: a long route
 * with gaps in its heights has thousands of bands, and each time the whole path is drawn.
 */
internal fun DrawScope.drawShadeBands(
    bands: List<ElevationChartShade.Band>,
    shape: ElevationShape,
    tint: Color,
    casing: Color
) {
    val columns = shadeColumns(bands, size.width).map { (shade, ranges) ->
        val color = shade?.let { parseHexColorOrDefault(it.hexColor, tint) } ?: tint
        val path = Path().apply {
            ranges.forEach { addRect(Rect(left = it.start, top = 0f, right = it.endInclusive, bottom = size.height)) }
        }
        color to path
    }
    for ((color, path) in columns) {
        clipPath(path) { drawPath(shape.areaPath, color.copy(alpha = SHADED_AREA_ALPHA)) }
    }
    drawPath(
        path = shape.linePath,
        color = casing.copy(alpha = CASING_ALPHA),
        style = Stroke(width = CasingWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
    for ((color, path) in columns) {
        clipPath(path) { drawPath(path = shape.linePath, color = color, style = shape.lineStroke) }
    }
}

/**
 * The columns of a plot [widthPx] wide that each shade of [bands] fills. They begin and end on whole
 * pixels, so that two that meet leave no seam, and a band too narrow to reach one is left out.
 */
internal fun shadeColumns(
    bands: List<ElevationChartShade.Band>,
    widthPx: Float
): Map<RouteShade?, List<ClosedFloatingPointRange<Float>>> = bands
    .map { band ->
        val left = (band.startFraction * widthPx).roundToInt().toFloat()
        val right = (band.endFraction * widthPx).roundToInt().toFloat()
        band.shade to left..right
    }
    .filter { (_, columns) -> columns.endInclusive > columns.start }
    .groupBy({ it.first }, { it.second })

/**
 * What [shade] says of the trail under [coloring], for the position the graph speaks: how steep it is,
 * or its difficulty grade. `null` where nothing was measured.
 */
internal fun shadeWords(resources: Resources, coloring: RouteColoring, shade: RouteShade?): String? = when {
    shade == null || coloring == RouteColoring.OFF -> null
    coloring == RouteColoring.DIFFICULTY ->
        TrailDifficulty.entries.firstOrNull { it.shade == shade }?.let { resources.getString(it.nameRes) }
    else -> {
        val from = RouteSteepness.lowerBoundPercent(shade).roundToInt()
        val to = RouteSteepness.thresholdsPercent.getOrNull(shade.step)?.roundToInt()
        if (to == null) {
            resources.getString(R.string.elevation_chart_grade_or_more, from)
        } else {
            resources.getString(R.string.elevation_chart_grade_range, from, to)
        }
    }
}
