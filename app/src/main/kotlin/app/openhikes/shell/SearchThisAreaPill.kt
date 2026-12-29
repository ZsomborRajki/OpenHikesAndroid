package app.openhikes.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons

private val PillMinHeight = 48.dp
private val PillIconSize = 18.dp
private val PillIconGap = 6.dp

/** Between the pill and what stands under it: its own notice, or other chrome moved down for it. */
private val PillStackGap = 8.dp

/** How far down from the pill's top edge other chrome starts while the pill is up. */
internal val SearchThisAreaPillClearance = PillMinHeight + PillStackGap

/**
 * The *Search This Area* pill at the top of the map, for community trails and for a places search
 * alike. While a search is out it says so and takes no tap. [testTag] tells the two apart, and
 * [notice] is what the last search has to say, drawn under the pill.
 */
@Composable
internal fun SearchThisAreaPill(
    isSearching: Boolean,
    isEnabled: Boolean,
    testTag: String,
    topStartPadding: Dp,
    topPadding: Dp,
    onSearch: () -> Unit,
    endPadding: Dp,
    notice: @Composable () -> Unit = {}
) {
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = topStartPadding, top = topPadding, end = endPadding)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(PillStackGap)
        ) {
            FilledTonalButton(
                onClick = onSearch,
                enabled = isEnabled && !isSearching,
                shape = CircleShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = PillMinHeight)
                    .testTag(testTag)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Search),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = PillIconGap)
                        .size(PillIconSize)
                )
                Text(
                    text = stringResource(
                        if (isSearching) R.string.map_search_area_searching else R.string.map_search_area_label
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            notice()
        }
    }
}
