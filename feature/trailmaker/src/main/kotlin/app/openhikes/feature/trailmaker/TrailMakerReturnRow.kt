package app.openhikes.feature.trailmaker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val RailWidth = 24.dp
private val RailSpacing = 12.dp
private val RowMinHeight = 52.dp
private val TouchTarget = 48.dp
private val SmallIconSize = 18.dp
private val RowVerticalPadding = 8.dp
private val NoticeSpacing = 6.dp

/**
 * *Back to Start*, under a route long enough to be a loop and above *Add Stop*: the row that closes
 * the loop, and once it is closed the row that stands for the way back, with what is wrong with
 * that leg when it could not follow a mapped path and the button that opens the loop again.
 */
@Composable
internal fun TrailReturnRow(
    state: TrailReturnRowState,
    distanceUnit: DistanceUnit,
    enabled: Boolean,
    onSetReturnsToStart: (Boolean) -> Unit
) {
    if (state.isClosed) {
        ClosedReturnRow(
            state = state,
            distanceUnit = distanceUnit,
            enabled = enabled,
            onOpen = { onSetReturnsToStart(false) }
        )
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RowMinHeight)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.trail_return_to_start_action),
                    onClick = { onSetReturnsToStart(true) }
                )
                .semantics(mergeDescendants = true) {}
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ReturnRail()
            Spacer(modifier = Modifier.width(RailSpacing))
            Text(
                text = stringResource(R.string.trail_return_to_start),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun ClosedReturnRow(
    state: TrailReturnRowState,
    distanceUnit: DistanceUnit,
    enabled: Boolean,
    onOpen: () -> Unit
) {
    val title = stringResource(R.string.trail_return_to_start)
    val along = stringResource(
        R.string.trail_stop_along_route,
        HikeMetricsFormatter.formatDistance(state.loopDistanceMeters, distanceUnit)
    )
    // A way back that could not follow a mapped path is drawn straight; say so, not only on the map.
    val wayBack = state.wayBackSnap?.takeIf { it.isDegraded }
    val notice = wayBack?.let { legNoticeText(it) }
    val isWarning = wayBack?.isWarning == true
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ReturnRail()
        Spacer(modifier = Modifier.width(RailSpacing))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = RowVerticalPadding)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_RETURNS)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = along,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (notice != null) {
                val tint = if (isWarning) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NoticeSpacing)
                ) {
                    Icon(
                        painter = painterResource(if (isWarning) OpenHikesIcons.Warning else OpenHikesIcons.Info),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(SmallIconSize)
                    )
                    Text(text = notice, style = MaterialTheme.typography.bodySmall, color = tint)
                }
            }
        }
        IconButton(
            onClick = onOpen,
            enabled = enabled,
            modifier = Modifier
                .defaultMinSize(minWidth = TouchTarget, minHeight = TouchTarget)
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_RETURN_REMOVE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = stringResource(R.string.trail_stop_delete_description, title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(SmallIconSize)
            )
        }
    }
}

@Composable
private fun ReturnRail() {
    Box(
        modifier = Modifier
            .width(RailWidth)
            .fillMaxHeight(),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Loop),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(SmallIconSize)
        )
    }
}
