package app.openhikes.core.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val KindChipMinHeight = 48.dp
private val KindChipIconSize = 18.dp
private val KindChipSpacing = 8.dp

/**
 * The place-kind chips a search for places asks with: one per kind OpenStreetMap is asked for.
 * The same app-wide choice wherever places are searched (*Places Around Trail*, *Places Nearby*,
 * Trail Maker), so one switched off in one is off in all. [trailingChips] go after the kinds in the
 * same row, for a screen that asks about more than places (Trail Maker's *Photos*).
 */
@Composable
fun TrailPlaceKindChips(
    shownSymbols: Set<TrailPlaceSymbol>,
    onToggleSymbol: (TrailPlaceSymbol, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trailingChips: @Composable RowScope.() -> Unit = {}
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(KindChipSpacing),
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        TrailPointQuery.searchableSymbols.forEach { symbol ->
            val selected = symbol in shownSymbols
            FilterChip(
                selected = selected,
                onClick = { onToggleSymbol(symbol, !selected) },
                enabled = enabled,
                label = { Text(text = stringResource(symbol.chipLabelRes())) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(symbol.iconRes()),
                        contentDescription = null,
                        modifier = Modifier.size(KindChipIconSize)
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = symbol.tintColor(),
                    selectedLabelColor = Color.White,
                    selectedLeadingIconColor = Color.White
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = KindChipMinHeight)
                    .testTag(OpenHikesTestTags.trailPlaceKindChip(symbol.rawValue))
            )
        }
        trailingChips()
    }
}
