package app.openhikes.shell

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ElevatedAssistChip
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlBorder
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.ui.haptics.withToggleHaptics
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.hikes.R as HikesR

private val HomeChipSpacing = 6.dp
private val HomeChipElevation = 2.dp
private val HomeChipRowTopPadding = 6.dp

// A 20dp label plus padding makes a 36dp pill. Material reserves a 48dp touch target around
// it, and the pill grows with the label at large font scales.
private val HomeChipContentPadding = PaddingValues(start = 10.dp, top = 8.dp, end = 8.dp, bottom = 8.dp)

/**
 * Height the chip row takes at default font scale. Only a first-frame estimate: the row reports
 * its measured height, because chips grow with the hiker's font scale.
 */
internal val HomeChipRowDefaultExtent = 48.dp + HomeChipRowTopPadding

/** Insets of the chip row where it floats over the map, lined up with the search pill above. */
internal val HomeChipRowOverMapPadding = PaddingValues(start = 12.dp, top = HomeChipRowTopPadding, end = 12.dp)

/**
 * The home screen's shortcut chips: *Community trails* switches the sheet and the map between the
 * hiker's own library and OpenStreetMap trails nearby, and *Make a trail* and *Offline maps* open
 * their screens. *Import GPX* opens the document picker in My Hikes.
 *
 * [showsCommunityChip] is off in UI test launches that configure no community scenario, so those
 * journeys never reach for the network.
 */
@Immutable
data class HomeChipsState(
    val showsCommunityChip: Boolean = false,
    val isCommunitySelected: Boolean = false,
    val onToggleCommunity: () -> Unit = {},
    val onOpenTrailMaker: () -> Unit = {},
    val onImportGpx: () -> Unit = {},
    val importRequested: Boolean = false,
    val onImportRequestConsumed: () -> Unit = {},
    val onOpenOfflineMaps: () -> Unit = {}
) {
    /** Whether the sheet lists community trails instead of the hiker's own library. */
    val browsesCommunity: Boolean
        get() = showsCommunityChip && isCommunitySelected
}

/**
 * Horizontally scrolling row of [chips], shown under the search field the way Google Maps shows
 * its category chips: floating over the map on compact windows ([floatsOverMap]), or flat inside
 * the side panel on wide ones.
 *
 * Over the map the row is only as wide as its chips (and scrolls once they overflow), so taps and
 * pans beside the last chip reach the map instead of the row's scroll handling.
 */
@Composable
internal fun HomeChipRow(
    chips: HomeChipsState,
    floatsOverMap: Boolean,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(vertical = 4.dp)
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(HomeChipSpacing),
        modifier = modifier
            .then(if (floatsOverMap) Modifier else Modifier.fillMaxWidth())
            .horizontalScroll(rememberScrollState())
            .padding(contentPadding)
    ) {
        if (chips.showsCommunityChip) {
            CommunityChip(
                isSelected = chips.isCommunitySelected,
                floatsOverMap = floatsOverMap,
                onToggle = withToggleHaptics(chips.isCommunitySelected, chips.onToggleCommunity)
            )
        }
        HomeShortcutChip(
            iconRes = OpenHikesIcons.Route,
            labelRes = R.string.action_make_trail,
            testTag = OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON,
            floatsOverMap = floatsOverMap,
            onClick = chips.onOpenTrailMaker
        )
        HomeShortcutChip(
            iconRes = OpenHikesIcons.UploadFile,
            labelRes = HikesR.string.hikes_import_gpx,
            testTag = OpenHikesTestTags.IMPORT_GPX_BUTTON,
            floatsOverMap = floatsOverMap,
            onClick = chips.onImportGpx
        )
        HomeShortcutChip(
            iconRes = OpenHikesIcons.Download,
            labelRes = R.string.home_chip_offline_maps,
            testTag = OpenHikesTestTags.HOME_OFFLINE_MAPS_CHIP,
            floatsOverMap = floatsOverMap,
            onClick = chips.onOpenOfflineMaps
        )
    }
}

@Composable
private fun CommunityChip(isSelected: Boolean, floatsOverMap: Boolean, onToggle: () -> Unit) {
    val label: @Composable () -> Unit = {
        Text(text = stringResource(R.string.home_chip_community), maxLines = 1)
    }
    val leadingIcon: @Composable () -> Unit = {
        Icon(
            painter = painterResource(if (isSelected) OpenHikesIcons.Check else OpenHikesIcons.Hiking),
            contentDescription = null,
            modifier = Modifier.size(FilterChipDefaults.IconSize)
        )
    }
    val chipModifier = Modifier.testTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY)
    if (floatsOverMap) {
        ElevatedFilterChip(
            selected = isSelected,
            onClick = onToggle,
            label = label,
            leadingIcon = leadingIcon,
            shape = CircleShape,
            contentPadding = HomeChipContentPadding,
            elevation = FilterChipDefaults.elevatedFilterChipElevation(elevation = HomeChipElevation),
            border = MaterialTheme.colorScheme.mapControlBorder,
            colors = FilterChipDefaults.elevatedFilterChipColors(
                containerColor = MaterialTheme.colorScheme.mapControlSurface,
                labelColor = MaterialTheme.colorScheme.onSurface,
                iconColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = chipModifier
        )
    } else {
        FilterChip(
            selected = isSelected,
            onClick = onToggle,
            label = label,
            leadingIcon = leadingIcon,
            shape = CircleShape,
            contentPadding = HomeChipContentPadding,
            modifier = chipModifier
        )
    }
}

@Composable
private fun HomeShortcutChip(
    iconRes: Int,
    labelRes: Int,
    testTag: String,
    floatsOverMap: Boolean,
    onClick: () -> Unit
) {
    val label: @Composable () -> Unit = { Text(text = stringResource(labelRes), maxLines = 1) }
    val leadingIcon: @Composable () -> Unit = {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(AssistChipDefaults.IconSize)
        )
    }
    val chipModifier = Modifier.testTag(testTag)
    if (floatsOverMap) {
        ElevatedAssistChip(
            onClick = onClick,
            label = label,
            leadingIcon = leadingIcon,
            shape = CircleShape,
            contentPadding = HomeChipContentPadding,
            elevation = AssistChipDefaults.elevatedAssistChipElevation(elevation = HomeChipElevation),
            border = MaterialTheme.colorScheme.mapControlBorder,
            colors = AssistChipDefaults.elevatedAssistChipColors(
                containerColor = MaterialTheme.colorScheme.mapControlSurface,
                labelColor = MaterialTheme.colorScheme.onSurface,
                leadingIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = chipModifier
        )
    } else {
        AssistChip(
            onClick = onClick,
            label = label,
            leadingIcon = leadingIcon,
            shape = CircleShape,
            contentPadding = HomeChipContentPadding,
            modifier = chipModifier
        )
    }
}
