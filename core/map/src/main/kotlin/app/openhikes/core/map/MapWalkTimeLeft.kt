package app.openhikes.core.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

/**
 * How long the walk under way has left, standing on the walked hike's own line halfway along the
 * way ahead, drawn by [TrailMapHost].
 *
 * The shell sends one only while the map draws [hikeId]'s route and no recording is under way, so
 * the figure is never left standing on another hike's line or in a field. [coordinate] is a point
 * of the walked line itself, never of the gap a pause leaves, and [minutesLeft] is the whole-minute
 * figure the hike's screen shows too (see [app.openhikes.core.model.WalkTimeLeft.minutesLeft]).
 */
@Immutable
data class MapWalkTimeLeft(val hikeId: HikeId, val coordinate: GeoCoordinate, val minutesLeft: Int)

private val BubbleMinHeight = 32.dp
private val BubblePaddingHorizontal = 10.dp
private val BubblePaddingVertical = 6.dp
private val BubbleShadowElevation = 3.dp

/** Seconds in one of [MapWalkTimeLeft.minutesLeft]'s minutes. */
private const val SECONDS_PER_MINUTE = 60.0

/**
 * The capsule [MapWalkTimeLeft] is drawn in: the trail maker's route-time capsule, in the
 * primary color, reading “1h 25m left”. TalkBack reads the figure in words, once, when it lands on
 * it; the capsule is not a live region, so the figure counting down is never announced.
 *
 * It is not a button and takes no touch: it shows only while the walked hike's own screen, or one
 * about that hike, holds the map, so there is nothing for it to open, and opening the hike from a
 * screen above would take the map from that screen. A finger on it reaches the map beneath.
 *
 * With [isSpoken] false the capsule says nothing itself and leaves that to [modifier]: the map
 * offers it to accessibility services only while it shows in full.
 */
@Composable
fun WalkTimeLeftBubble(minutesLeft: Int, modifier: Modifier = Modifier, isSpoken: Boolean = true) {
    val seconds = minutesLeft * SECONDS_PER_MINUTE
    val label = stringResource(R.string.map_walk_time_left, HikeMetricsFormatter.formatDuration(seconds))
    val spoken = walkTimeLeftSpokenLabel(minutesLeft)
    // Not a Surface: a Surface takes every touch on it, and the capsule is a label on the line, so
    // a finger on it pans the map and a tap on it is a tap on the line under it, as on iOS.
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minHeight = BubbleMinHeight)
            .shadow(elevation = BubbleShadowElevation, shape = CircleShape)
            .background(color = MaterialTheme.colorScheme.primary, shape = CircleShape)
            .testTag(OpenHikesTestTags.WALK_TIME_LEFT)
            .clearAndSetSemantics {
                if (isSpoken) {
                    this.contentDescription = spoken
                    this.text = AnnotatedString(label)
                }
            }
            .padding(horizontal = BubblePaddingHorizontal, vertical = BubblePaddingVertical)
    ) {
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onPrimary,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/** What TalkBack hears for [minutesLeft]: “1 hour 25 minutes left”. */
@Composable
internal fun walkTimeLeftSpokenLabel(minutesLeft: Int): String = stringResource(
    R.string.map_walk_time_left,
    HikeMetricsFormatter.formatSpokenDuration(minutesLeft * SECONDS_PER_MINUTE)
)

/**
 * Whether the time-left capsule, [bubble] in size and centered on [anchor], would cover the
 * hiker's dot at [dot] or come within [clearance] of it, all in pixels on the map. The capsule
 * stands halfway along the way ahead, so this happens only once so little of the walk is left on
 * screen that there is no room for both; the map then leaves the capsule out and the hike's
 * screen still states the time.
 */
internal fun walkTimeLeftCoversDot(anchor: Offset, bubble: Size, dot: Offset, clearance: Float): Boolean {
    val halfWidth = bubble.width / 2f + clearance
    val halfHeight = bubble.height / 2f + clearance
    return dot.x >= anchor.x - halfWidth &&
        dot.x <= anchor.x + halfWidth &&
        dot.y >= anchor.y - halfHeight &&
        dot.y <= anchor.y + halfHeight
}
