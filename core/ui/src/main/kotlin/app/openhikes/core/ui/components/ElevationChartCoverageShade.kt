package app.openhikes.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.stringResource
import app.openhikes.core.model.ElevationChartCoverage
import app.openhikes.core.ui.R

/**
 * How faintly a stretch a walk left out is drawn, line and fill. A hike can be given a gray of its
 * own in Route Style; drawn as heavily as a hiked stretch, a left-out one would then be the same
 * line over the same fill, so it is fainter as well as gray.
 */
private const val MUTED_LINE_ALPHA = 0.55f
private const val MUTED_AREA_ALPHA = 0.12f

/** The profile's line and the fill under it, as the plot has built them for its size. */
internal class ElevationShape(val linePath: Path, val areaPath: Path, val lineStroke: Stroke)

/** What one kind of stretch is drawn in. */
internal class ElevationShapeColors(val line: Color, val area: Brush) {
    companion object {
        /** A stretch the walk left out: the profile in [gray], fainter. */
        fun muted(gray: Color) = ElevationShapeColors(
            line = gray.copy(alpha = MUTED_LINE_ALPHA),
            area = SolidColor(gray.copy(alpha = MUTED_AREA_ALPHA))
        )
    }
}

/**
 * Draws the profile once per band of [bands], each clipped to its own columns of the plot: the
 * stretches a walk covered in [covered], the rest in [leftOut]. Each clip runs the full height, so a
 * stroke's round caps are cut only at a band's own edges, where the next band picks the line up.
 */
internal fun DrawScope.drawCoverageBands(
    bands: List<ElevationChartCoverage.Band>,
    shape: ElevationShape,
    covered: ElevationShapeColors,
    leftOut: ElevationShapeColors
) {
    for (band in bands) {
        val colors = if (band.isCovered) covered else leftOut
        clipRect(
            left = band.startFraction.toFloat() * size.width,
            top = 0f,
            right = band.endFraction.toFloat() * size.width,
            bottom = size.height
        ) {
            drawPath(shape.areaPath, colors.area)
            drawPath(path = shape.linePath, color = colors.line, style = shape.lineStroke)
        }
    }
}

/**
 * [position] as a walk's graph says it: ending with whether the walk covered the point at
 * [distanceMeters], which the graph otherwise tells in colour alone.
 */
@Composable
@ReadOnlyComposable
internal fun spokenWithCoverage(position: String, coverage: ElevationChartCoverage, distanceMeters: Double): String {
    val hiked = if (coverage.covers(distanceMeters)) {
        R.string.elevation_chart_hiked
    } else {
        R.string.elevation_chart_not_hiked
    }
    return stringResource(R.string.elevation_chart_state_with_coverage, position, stringResource(hiked))
}
