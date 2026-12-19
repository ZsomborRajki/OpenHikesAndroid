package app.openhikes.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.StorageBreakdown
import app.openhikes.core.model.StorageBreakdown.Part
import app.openhikes.core.ui.format.storageSizeText
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val RowHorizontalPadding = 16.dp
private val RowVerticalPadding = 12.dp
private val SummaryVerticalPadding = 16.dp
private val SummarySpacing = 12.dp
private val NavigationRowMinHeight = 56.dp
private val InfoRowMinHeight = 52.dp
private val ActionRowMinHeight = 52.dp
private val RowSpacing = 8.dp
private val ChevronSize = 20.dp
private val MarkerSize = 10.dp
private val BarHeight = 12.dp
private val BarGap = 2.dp
private const val DISABLED_CONTENT_ALPHA = 0.38f

/** What the hiker can do in [SettingsStorageSection]. */
internal class SettingsStorageActions(
    val onOpenOfflineMaps: () -> Unit = {},
    val onClearMapCache: () -> Unit = {},
    val onAutoSaveTilesChange: (Boolean) -> Unit = {},
    val onDeleteAllKeptTiles: () -> Unit = {}
)

/**
 * Settings' *Storage* section: what OpenHikes keeps on this device as one total and a bar, the
 * amounts the bar is made of, the *Auto-Save Tiles* switch, *Clear Map Cache*, which frees only
 * what can be fetched again, and *Delete All Saved Tiles*, which also takes the maps the hikes kept.
 *
 * Each figure is `null` until measured, and the cache is `null` again while a clear is under way,
 * which also disables the button. The total and the bar wait for every figure: a total of two
 * figures and a placeholder would be a number the rows under it do not add up to.
 *
 * Under *Maps Saved with Hikes*, read with it, a line for each allowance in [fullKeptTileQuotas]:
 * which maps share it and how much, that it has no room left for part of the map around at least
 * one hike, and that deleting hikes' saved tiles frees room.
 */
@Composable
internal fun SettingsStorageSection(
    offlineMapsBytes: Long,
    photoBytes: Long?,
    mapCacheBytes: Long?,
    canClearMapCache: Boolean,
    keptTileBytes: Long?,
    autoSavesTiles: Boolean,
    actions: SettingsStorageActions,
    keptTilesDeleteFailed: Boolean = false,
    fullKeptTileQuotas: Set<KeptTileQuota> = emptySet()
) {
    val breakdown = storageBreakdown(offlineMapsBytes, photoBytes, mapCacheBytes, keptTileBytes)
    var confirmsDeleteAll by rememberSaveable { mutableStateOf(false) }
    SettingsSection(
        title = stringResource(R.string.settings_section_storage),
        footer = stringResource(R.string.settings_map_cache_footer)
    ) {
        StorageSummary(breakdown = breakdown)
        SectionDivider()
        StorageAmountRows(
            offlineMapsBytes = offlineMapsBytes,
            keptTileBytes = keptTileBytes,
            fullKeptTileQuotas = fullKeptTileQuotas,
            photoBytes = photoBytes,
            mapCacheBytes = mapCacheBytes,
            onOpenOfflineMaps = actions.onOpenOfflineMaps
        )
        SectionDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.settings_auto_save_tiles_title),
            summary = stringResource(R.string.settings_auto_save_tiles_summary),
            checked = autoSavesTiles,
            onCheckedChange = actions.onAutoSaveTilesChange,
            testTag = OpenHikesTestTags.AUTO_SAVE_TILES_TOGGLE
        )
        SectionDivider()
        StorageActionRow(
            title = stringResource(R.string.settings_clear_map_cache),
            enabled = mapCacheBytes != null && canClearMapCache,
            isDestructive = false,
            testTag = OpenHikesTestTags.SETTINGS_CLEAR_MAP_CACHE,
            onClick = actions.onClearMapCache
        )
        SectionDivider()
        StorageActionRow(
            title = stringResource(R.string.settings_delete_saved_tiles),
            enabled = keptTileBytes != null && mapCacheBytes != null && (keptTileBytes > 0L || canClearMapCache),
            isDestructive = true,
            testTag = OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES,
            onClick = { confirmsDeleteAll = true }
        )
        if (keptTilesDeleteFailed) DeleteSavedTilesFailure()
    }
    if (confirmsDeleteAll) {
        DeleteSavedTilesDialog(
            onConfirm = {
                confirmsDeleteAll = false
                actions.onDeleteAllKeptTiles()
            },
            onDismiss = { confirmsDeleteAll = false }
        )
    }
}

/** The amounts the bar is made of, in its order, each row with its marker. */
@Composable
private fun ColumnScope.StorageAmountRows(
    offlineMapsBytes: Long,
    keptTileBytes: Long?,
    fullKeptTileQuotas: Set<KeptTileQuota>,
    photoBytes: Long?,
    mapCacheBytes: Long?,
    onOpenOfflineMaps: () -> Unit
) {
    OfflineMapsStorageRow(bytes = offlineMapsBytes, onClick = onOpenOfflineMaps)
    SectionDivider()
    StorageAmountRow(
        part = Part.HIKE_MAPS,
        title = stringResource(R.string.settings_hike_maps_title),
        bytes = keptTileBytes,
        testTag = OpenHikesTestTags.SETTINGS_HIKE_MAPS_ROW,
        notes = fullKeptTileQuotas.map { quota -> allowanceFullNote(quota) }
    )
    SectionDivider()
    StorageAmountRow(
        part = Part.PHOTOS,
        title = stringResource(R.string.settings_photos_storage_title),
        bytes = photoBytes,
        testTag = OpenHikesTestTags.SETTINGS_PHOTOS_STORAGE_ROW
    )
    SectionDivider()
    StorageAmountRow(
        part = Part.MAP_CACHE,
        title = stringResource(R.string.settings_map_cache_title),
        bytes = mapCacheBytes,
        testTag = OpenHikesTestTags.SETTINGS_MAP_CACHE_ROW
    )
}

/** Every figure, or `null` while any is still being measured. */
private fun storageBreakdown(
    offlineMapsBytes: Long,
    photoBytes: Long?,
    mapCacheBytes: Long?,
    keptTileBytes: Long?
): StorageBreakdown? = if (photoBytes != null && mapCacheBytes != null && keptTileBytes != null) {
    StorageBreakdown(
        offlineMapsBytes = offlineMapsBytes,
        photoBytes = photoBytes,
        mapCacheBytes = mapCacheBytes,
        hikeMapsBytes = keptTileBytes
    )
} else {
    null
}

/** Says a *Delete All Saved Tiles* left some behind; the amount above shows what. */
@Composable
private fun DeleteSavedTilesFailure() {
    Text(
        text = stringResource(R.string.settings_delete_saved_tiles_failed),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(start = RowHorizontalPadding, end = RowHorizontalPadding, bottom = RowVerticalPadding)
            .testTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES_FAILED)
    )
}

/** Asks before every hike loses its offline maps, as iPhone does; Cancel and Back keep them. */
@Composable
private fun DeleteSavedTilesDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES_DIALOG),
        title = { Text(text = stringResource(R.string.settings_delete_saved_tiles_dialog_title)) },
        text = { Text(text = stringResource(R.string.settings_delete_saved_tiles_dialog_message)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier
                    .defaultMinSize(minHeight = ActionRowMinHeight)
                    .testTag(OpenHikesTestTags.SETTINGS_DELETE_SAVED_TILES_CONFIRM)
            ) {
                Text(
                    text = stringResource(R.string.settings_delete_saved_tiles_confirm),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.defaultMinSize(minHeight = ActionRowMinHeight)) {
                Text(text = stringResource(R.string.settings_delete_saved_tiles_cancel))
            }
        }
    )
}

@Composable
private fun StorageSummary(breakdown: StorageBreakdown?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = SummaryVerticalPadding)
            .testTag(OpenHikesTestTags.SETTINGS_STORAGE_TOTAL),
        verticalArrangement = Arrangement.spacedBy(SummarySpacing)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(RowSpacing)) {
            Text(
                text = stringResource(R.string.settings_storage_on_this_device),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            StorageAmount(bytes = breakdown?.totalBytes, style = MaterialTheme.typography.titleMedium)
        }
        StorageBar(breakdown = breakdown)
    }
}

/**
 * One segment a part, as wide as [StorageBreakdown.shareOf] says, on an empty track until every
 * part is measured. It carries no semantics of its own: the rows under it read every amount.
 */
@Composable
private fun StorageBar(breakdown: StorageBreakdown?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(BarHeight)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        horizontalArrangement = Arrangement.spacedBy(BarGap)
    ) {
        if (breakdown != null) {
            for (part in Part.entries) {
                val share = breakdown.shareOf(part)
                if (share > 0.0) {
                    Box(
                        modifier = Modifier
                            .weight(share.toFloat())
                            .fillMaxHeight()
                            .background(part.markerColor())
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineMapsStorageRow(bytes: Long, onClick: () -> Unit) {
    val value = if (bytes > 0L) {
        storageSizeText(bytes)
    } else {
        stringResource(R.string.settings_offline_maps_empty)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = NavigationRowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(OpenHikesTestTags.SETTINGS_OFFLINE_MAPS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowSpacing)
    ) {
        StorageMarker(color = Part.OFFLINE_MAPS.markerColor())
        Text(
            text = stringResource(R.string.settings_offline_maps_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Icon(
            painter = painterResource(OpenHikesIcons.ChevronRight),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(ChevronSize)
        )
    }
}

/**
 * One amount with its marker, and under it [notes] about that amount, all one element so a screen
 * reader reads them once, together.
 */
@Composable
private fun StorageAmountRow(
    part: Part,
    title: String,
    bytes: Long?,
    testTag: String,
    notes: List<String> = emptyList()
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = InfoRowMinHeight)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(testTag),
        // Without notes the amount sits centered in the row's least height, as it always has.
        verticalArrangement = Arrangement.spacedBy(RowSpacing, Alignment.CenterVertically)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RowSpacing)
        ) {
            StorageMarker(color = part.markerColor())
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            StorageAmount(bytes = bytes, style = MaterialTheme.typography.bodyMedium)
        }
        for (note in notes) {
            Text(
                text = note,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OpenHikesTestTags.SETTINGS_KEPT_TILES_ALLOWANCE_FULL)
            )
        }
    }
}

/**
 * Which maps share [quota] and how much (written as Storage writes sizes), that it has no room left,
 * and what frees room.
 */
@Composable
private fun allowanceFullNote(quota: KeptTileQuota): String = when (quota) {
    KeptTileQuota.STADIA -> stringResource(
        R.string.settings_stadia_tiles_allowance_full,
        storageSizeText(quota.byteLimit)
    )
}

@Composable
private fun StorageActionRow(
    title: String,
    enabled: Boolean,
    isDestructive: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val color = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_CONTENT_ALPHA)
        isDestructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = ActionRowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(testTag),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = color
        )
    }
}

/** An amount, or "…" read aloud as *Measuring* until it is known. */
@Composable
private fun StorageAmount(bytes: Long?, style: TextStyle) {
    val measuring = stringResource(R.string.settings_storage_measuring_description)
    val placeholder = stringResource(R.string.settings_photos_storage_measuring)
    Text(
        text = if (bytes != null) storageSizeText(bytes) else placeholder,
        style = style,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (bytes == null) Modifier.semantics { contentDescription = measuring } else Modifier
    )
}

/** The dot a row wears to say which segment of the bar is its own. */
@Composable
private fun StorageMarker(color: Color) {
    Box(
        modifier = Modifier
            .size(MarkerSize)
            .clip(CircleShape)
            .background(color)
    )
}

/**
 * Theme roles rather than fixed colors, so the bar follows dynamic color and dark theme: the
 * countries take the primary, the maps kept with hikes the secondary, the photos the tertiary, and
 * the cache the outline's neutral gray, as what can always be fetched again.
 */
@Composable
@ReadOnlyComposable
private fun Part.markerColor(): Color = when (this) {
    Part.OFFLINE_MAPS -> MaterialTheme.colorScheme.primary
    Part.HIKE_MAPS -> MaterialTheme.colorScheme.secondary
    Part.PHOTOS -> MaterialTheme.colorScheme.tertiary
    Part.MAP_CACHE -> MaterialTheme.colorScheme.outline
}
