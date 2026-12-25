package app.openhikes.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.MapBasemapNotice
import app.openhikes.core.ui.format.mapStyleDisplayName
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val NoticeCornerRadius = 24.dp
private val NoticeElevation = 3.dp
private val NoticeTouchMin = 48.dp
private val NoticeIconSize = 20.dp
private val EmptyBasemapNoticeFlow: StateFlow<MapBasemapNotice?> = MutableStateFlow(null)

/**
 * The basemap notice shown with the status badges at the top leading edge of the map, and what
 * its action and Close button do.
 */
@Immutable
data class MapBasemapChromeState(
    val noticeFlow: StateFlow<MapBasemapNotice?> = EmptyBasemapNoticeFlow,
    val onUseDownloadedMap: () -> Unit = {},
    val onOpenOfflineMaps: () -> Unit = {},
    val onOpenMapModes: () -> Unit = {},
    val onDismiss: (MapBasemapNotice) -> Unit = {}
)

/**
 * Collects the notice in this leaf only, so a change never recomposes the rest of the map chrome.
 */
@Composable
internal fun MapBasemapNoticeSlot(chrome: MapBasemapChromeState, modifier: Modifier = Modifier) {
    val notice by chrome.noticeFlow.collectAsStateWithLifecycle()
    val current = notice ?: return
    MapBasemapNoticeCard(
        notice = current,
        onAction = when (current) {
            is MapBasemapNotice.OfferDownloadedMap -> chrome.onUseDownloadedMap
            MapBasemapNotice.DownloadsUnreadable -> chrome.onOpenOfflineMaps
            is MapBasemapNotice.TilesRefused -> chrome.onOpenMapModes
        },
        onDismiss = { chrome.onDismiss(current) },
        modifier = modifier
    )
}

/**
 * Says why the map cannot draw its basemap, with one action that fixes or explains it. The text
 * and the action are one button, read as one; the notice is announced once when it appears.
 */
@Composable
internal fun MapBasemapNoticeCard(
    notice: MapBasemapNotice,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (title, actionLabel) = noticeTexts(notice)
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        shadowElevation = NoticeElevation,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .defaultMinSize(minHeight = NoticeTouchMin)
                    .clickable(role = Role.Button, onClick = onAction)
                    .semantics(mergeDescendants = true) {}
                    .padding(start = 14.dp, top = 8.dp, end = 4.dp, bottom = 8.dp)
                    .testTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION)
            ) {
                Icon(
                    painter = painterResource(noticeIcon(notice)),
                    contentDescription = null,
                    modifier = Modifier.size(NoticeIconSize)
                )
                Column {
                    Text(text = title, style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        textDecoration = TextDecoration.Underline
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = NoticeTouchMin, minHeight = NoticeTouchMin)
                    .testTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_DISMISS)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Close),
                    contentDescription = stringResource(R.string.map_basemap_notice_dismiss_description),
                    modifier = Modifier.size(NoticeIconSize)
                )
            }
        }
    }
}

/** The notice's title and the label of its action. */
@Composable
private fun noticeTexts(notice: MapBasemapNotice): Pair<String, String> = when (notice) {
    is MapBasemapNotice.OfferDownloadedMap -> stringResource(
        R.string.map_basemap_offer_title,
        mapStyleDisplayName(notice.chosenStyleId)
    ) to stringResource(R.string.map_basemap_offer_action)
    MapBasemapNotice.DownloadsUnreadable ->
        stringResource(R.string.map_basemap_unreadable_title) to stringResource(R.string.map_basemap_unreadable_action)
    // Not the hiker's doing, and nothing they can fix but by choosing another map: no cause given.
    is MapBasemapNotice.TilesRefused ->
        stringResource(R.string.map_basemap_refused_title) to stringResource(R.string.map_basemap_refused_action)
}

private fun noticeIcon(notice: MapBasemapNotice): Int = when (notice) {
    is MapBasemapNotice.OfferDownloadedMap -> OpenHikesIcons.CloudOff
    MapBasemapNotice.DownloadsUnreadable -> OpenHikesIcons.Warning
    is MapBasemapNotice.TilesRefused -> OpenHikesIcons.Layers
}
