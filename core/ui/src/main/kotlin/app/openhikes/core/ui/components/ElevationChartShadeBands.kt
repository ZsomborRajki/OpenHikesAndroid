package app.openhikes.core.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.ElevationChartShade
import app.openhikes.core.ui.theme.parseHexColorOrDefault

/** Faint, so the line over it is what is read. The same figure as iOS. */
private const val SHADED_AREA_ALPHA = 0.3f

/**
 * The line's casing. The scale ends in burgundy and near-black, which a dark sheet swallows, and
 * begins in a yellow a light one does. The same figures as iOS.
 */
private const val CASING_ALPHA = 0.3f
private val CasingWidth = 4.5.dp

/**
 * Draws the profile once per band of [bands], each clipped to its own columns of the plot, in the
 * band's shade or, where nothing was measured, in the hike's own [tint]. Each band is one colour from
 * edge to edge, so two that meet do not blend. The whole line lies over a casing in [casing].
 */
internal fun DrawScope.drawShadeBands(
    bands: List<ElevationChartShade.Band>,
    shape: ElevationShape,
    tint: Color,
    casing: Color
) {
    val colors = bands.map { band -> band.shade?.let { parseHexColorOrDefault(it.hexColor, tint) } ?: tint }
    bands.forEachIndexed { index, band ->
        clipToBand(band) { drawPath(shape.areaPath, colors[index].copy(alpha = SHADED_AREA_ALPHA)) }
    }
    drawPath(
        path = shape.linePath,
        color = casing.copy(alpha = CASING_ALPHA),
        style = Stroke(width = CasingWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
    bands.forEachIndexed { index, band ->
        clipToBand(band) { drawPath(path = shape.linePath, color = colors[index], style = shape.lineStroke) }
    }
}

private fun DrawScope.clipToBand(band: ElevationChartShade.Band, draw: DrawScope.() -> Unit) {
    clipRect(
        left = band.startFraction.toFloat() * size.width,
        top = 0f,
        right = band.endFraction.toFloat() * size.width,
        bottom = size.height,
        block = draw
    )
}
