package app.openhikes.feature.hikes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val CheckCardCornerRadius = 24.dp
private val CheckCardMinHeight = 56.dp
private val CheckIconSize = 22.dp

private data class RouteCheckNoticeCopy(val title: String, val visibleSubtitle: String?, val spokenDescription: String)

/**
 * Notice card surfaced on Hike Detail whenever a recorded hike has unchecked trail-match sections
 * or non-pedestrian distance waiting for review in Edit Route.
 */
@Composable
internal fun HikeRouteCheckNoticeCard(
    routeEdit: RouteEdit,
    distanceUnit: DistanceUnit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!routeEdit.isOwedALook) return
    val copy = routeCheckNoticeCopy(routeEdit = routeEdit, distanceUnit = distanceUnit)
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(CheckCardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = CheckCardMinHeight)
            .testTag(OpenHikesTestTags.HIKE_ROUTE_CHECK)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = copy.spokenDescription
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Warning),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(CheckIconSize)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = copy.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                copy.visibleSubtitle?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
            Icon(
                painter = painterResource(OpenHikesIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }
}

@Composable
private fun routeCheckNoticeCopy(routeEdit: RouteEdit, distanceUnit: DistanceUnit): RouteCheckNoticeCopy {
    val title = stringResource(R.string.hike_route_check_title)
    val sections = routeEdit.uncheckedCount.takeIf { it > 0 }?.let { count ->
        pluralStringResource(R.plurals.hike_route_check_sections, count, count)
    }
    val notOnFoot = routeEdit.uncheckedNotOnFoot?.let { distance ->
        stringResource(
            R.string.hike_route_check_not_on_foot,
            HikeMetricsFormatter.formatDistance(distance.totalMeters, distanceUnit)
        )
    }
    val visibleSubtitle = joinPair(sections, notOnFoot, R.string.hike_route_check_summary_both)
    val spokenSubtitle = joinPair(sections, notOnFoot, R.string.hike_route_check_spoken_both)
    val spokenDescription = if (spokenSubtitle != null) {
        stringResource(R.string.hike_route_check_spoken_full, title, spokenSubtitle)
    } else {
        title
    }
    return RouteCheckNoticeCopy(
        title = title,
        visibleSubtitle = visibleSubtitle,
        spokenDescription = spokenDescription
    )
}

@Composable
private fun joinPair(first: String?, second: String?, formatRes: Int): String? = when {
    first != null && second != null -> stringResource(formatRes, first, second)
    first != null -> first
    else -> second
}
