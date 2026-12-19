package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileShortfall
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.storageSizeText
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val KeptTilesHorizontalPadding = 16.dp
private val KeptTilesVerticalPadding = 12.dp
private val KeptTilesSpacing = 12.dp
private val KeptTilesNoteSpacing = 4.dp
private val KeptTilesTouchTarget = 48.dp

/**
 * The map tiles *Auto-Save Tiles* kept around this hike, in its *On the Map* card: what they take,
 * a button deleting them, and, while more are being kept, a line saying so and how many there are,
 * or that the hike holds as many as one hike may. The amount and its label read as one element;
 * the button, a control of its own inside it, says what it deletes, as "Delete" alone would not.
 *
 * When a map's allowance had no room for part of the map around this hike ([KeptTileShortfall]),
 * the amount's element says so, read once with it: that part is not saved, and either the allowance
 * is full and deleting another hike's tiles frees room, or there is room again and viewing the map
 * near the trail saves it. That outranks "Auto-saving tiles…", which it would contradict.
 */
@Composable
internal fun HikeKeptTilesRow(keptTiles: HikeKeptTilesState, onDelete: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KeptTilesHorizontalPadding, vertical = KeptTilesVerticalPadding),
        verticalArrangement = Arrangement.spacedBy(KeptTilesNoteSpacing)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag(OpenHikesTestTags.HIKE_DETAIL_OFFLINE_TILES_ROW),
            verticalArrangement = Arrangement.spacedBy(KeptTilesNoteSpacing)
        ) {
            KeptTilesAmount(
                bytes = keptTiles.bytes,
                onDelete = onDelete.takeIf { keptTiles.tileCount > 0 }
            )
            keptTiles.shortfall?.let { shortfall ->
                Text(
                    text = shortfallNote(shortfall),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(OpenHikesTestTags.HIKE_DETAIL_KEPT_TILES_SHORTFALL)
                )
            }
        }
        keptTilesNote(keptTiles)?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OpenHikesTestTags.HIKE_DETAIL_AUTO_SAVE_NOTE)
            )
        }
    }
}

/** The label and the amount, and the delete button while there is something to delete. */
@Composable
private fun KeptTilesAmount(bytes: Long, onDelete: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = KeptTilesTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KeptTilesSpacing)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.CloudDownload),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.hike_detail_offline_tiles),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = storageSizeText(bytes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (onDelete != null) {
            DeleteKeptTilesButton(onDelete = onDelete)
        }
    }
}

@Composable
private fun DeleteKeptTilesButton(onDelete: () -> Unit) {
    IconButton(
        onClick = onDelete,
        modifier = Modifier
            .size(KeptTilesTouchTarget)
            .testTag(OpenHikesTestTags.HIKE_DETAIL_DELETE_OFFLINE_TILES)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Delete),
            contentDescription = stringResource(R.string.hike_detail_delete_offline_tiles),
            tint = MaterialTheme.colorScheme.error
        )
    }
}

/** What is missing and why, naming the maps sharing the allowance and its size as Storage writes it. */
@Composable
private fun shortfallNote(shortfall: KeptTileShortfall): String = when (shortfall.quota) {
    KeptTileQuota.STADIA -> if (shortfall.isFull) {
        stringResource(R.string.hike_detail_stadia_tiles_allowance_full, storageSizeText(shortfall.quota.byteLimit))
    } else {
        stringResource(R.string.hike_detail_stadia_tiles_room_again)
    }
}

@Composable
private fun keptTilesNote(keptTiles: HikeKeptTilesState): String? = when {
    !keptTiles.isSaving -> null
    // The count reads in the app language's digits and grouping; the plural is chosen on the number.
    keptTiles.isAtCap -> pluralStringResource(
        R.plurals.hike_detail_auto_saved_tiles_at_cap,
        keptTiles.tileCount,
        HikeMetricsFormatter.formatCount(keptTiles.tileCount)
    )

    // The shortfall above says what is saved and what is not; "auto-saving" here would contradict it.
    keptTiles.shortfall != null -> null

    else -> stringResource(
        R.string.hike_detail_auto_saving_tiles,
        HikeMetricsFormatter.formatCount(keptTiles.tileCount)
    )
}
