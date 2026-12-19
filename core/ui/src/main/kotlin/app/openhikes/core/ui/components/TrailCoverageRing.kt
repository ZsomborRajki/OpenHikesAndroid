package app.openhikes.core.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val RingSize = 40.dp
private val RingStroke = 4.dp
private val RingLabelInset = 6.dp
private val RingLabelMinFontSize = 6.sp
private const val FULL_SWEEP_DEGREES = 360f
private const val RING_START_DEGREES = -90f

/**
 * How much of a trail a walk covered, as a ring in the trail's [tint]: the arc is the share walked,
 * from the top and clockwise, and the faint track under it what it is a share of, so a row reads at
 * a glance as half, most, or all of the trail. A trail's own History leads each walk with it, and a
 * walk's row in the library's History ends with it.
 *
 * [label], when given, stands in the ring's middle, the whole percent without its sign as the iOS
 * app writes it there, and shrinks to fit the ring at any text size. The ring is decoration: the
 * row it sits in says the same in words, so it adds nothing to the row's semantics.
 */
@Composable
fun TrailCoverageRing(fraction: Double, tint: Color, modifier: Modifier = Modifier, label: String? = null) {
    val sweep = if (fraction.isFinite()) fraction.toFloat().coerceIn(0f, 1f) else 0f
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(RingSize)
            .clearAndSetSemantics {}
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = Stroke(width = RingStroke.toPx(), cap = StrokeCap.Round)
            drawArc(
                color = trackColor,
                startAngle = RING_START_DEGREES,
                sweepAngle = FULL_SWEEP_DEGREES,
                useCenter = false,
                style = stroke
            )
            drawArc(
                color = tint,
                startAngle = RING_START_DEGREES,
                sweepAngle = FULL_SWEEP_DEGREES * sweep,
                useCenter = false,
                style = stroke
            )
        }
        if (label != null) {
            val style = MaterialTheme.typography.labelSmall.copy(
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold
            )
            BasicText(
                text = label,
                style = style,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = RingLabelMinFontSize, maxFontSize = style.fontSize),
                modifier = Modifier.padding(RingLabelInset)
            )
        }
    }
}
