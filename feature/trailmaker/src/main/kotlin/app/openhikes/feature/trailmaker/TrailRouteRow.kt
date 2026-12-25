package app.openhikes.feature.trailmaker

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp

/**
 * The sizes of a row on the route card, which the stops and the way back to the start share, so that
 * their rail, words, and buttons line up.
 */
internal object TrailRouteRow {
    val RailWidth = 24.dp
    val RailSpacing = 12.dp
    val RailStemStroke = 2.dp
    val RowMinHeight = 52.dp
    val RowVerticalPadding = 8.dp
    val TouchTarget = 48.dp
    val SmallIconSize = 18.dp
    val NoticeSpacing = 6.dp
}

private val RailDashOn = 3.dp
private val RailDashOff = 4.dp

/** A stretch of the dashed line down the middle of the rail that strings the route's rows together. */
internal fun DrawScope.drawRailStem(color: Color, top: Float, bottom: Float) {
    drawLine(
        color = color,
        start = Offset(size.width / 2f, top),
        end = Offset(size.width / 2f, bottom),
        strokeWidth = TrailRouteRow.RailStemStroke.toPx(),
        cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(RailDashOn.toPx(), RailDashOff.toPx()), 0f)
    )
}
