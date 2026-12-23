package app.openhikes.feature.hikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeRouteStatistics
import app.openhikes.core.model.RouteShape
import app.openhikes.core.ui.format.label
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import java.time.ZoneId

private val DotSize = 10.sp
private val DotSpacing = 6.dp

/**
 * The line under a hike's name, as on iOS: a dot of the hike's colour, what kind of line it is, then
 * when it was hiked.
 */
@Composable
internal fun HikeHeaderSubtitle(
    hike: Hike,
    shape: RouteShape?,
    statistics: HikeRouteStatistics?,
    zoneId: ZoneId,
    is24Hour: Boolean
) {
    val whenHiked = HikeDetailWords.whenHiked(
        dateEpochMillis = hike.dateEpochMillis,
        statistics = statistics,
        locale = LocalConfiguration.current.locales[0],
        zoneId = zoneId,
        is24Hour = is24Hour
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(DotSpacing),
        modifier = Modifier.testTag(OpenHikesTestTags.HIKE_DETAIL_SUBTITLE).semantics(mergeDescendants = true) {}
    ) {
        Box(
            modifier = Modifier
                // Stands on the first line of the text and grows with it, about a capital's height.
                .alignBy { it.measuredHeight }
                .size(with(LocalDensity.current) { DotSize.toDp() })
                .background(
                    color = parseHexColorOrDefault(hike.tintHex, MaterialTheme.colorScheme.primary).toOpaque(),
                    shape = CircleShape
                )
        )
        Text(
            text = listOfNotNull(shape?.let { stringResource(it.label) }, whenHiked).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alignByBaseline()
        )
    }
}
