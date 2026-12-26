package app.openhikes.feature.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.testing.OpenHikesTestTags

@Composable
internal fun SettingsRoute(
    onClose: () -> Unit,
    onOpenCategory: (SettingsCategory) -> Unit,
    onOpenOfflineMaps: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val libraryBackup = viewModel.libraryBackup.collectAsStateWithLifecycle()
    val drive = viewModel.driveSync.state.collectAsStateWithLifecycle()
    SettingsScreen(
        uiState = uiState,
        onClose = onClose,
        onOpenCategory = onOpenCategory,
        onOpenOfflineMaps = onOpenOfflineMaps,
        onRetrySave = viewModel::onRetrySave,
        onDismissSaveError = viewModel::onDismissSaveError,
        drive = { drive.value },
        libraryBackup = { libraryBackup.value }
    )
}

/** The menu and the page it opens share a title, including in translation. */
@get:StringRes
internal val SettingsCategory.title: Int
    get() = when (this) {
        SettingsCategory.HIKING -> R.string.settings_hiking
        SettingsCategory.NOTIFICATIONS -> R.string.settings_notifications
        SettingsCategory.HEALTH_PHOTOS -> R.string.settings_health_photos
        SettingsCategory.STORAGE -> R.string.settings_section_storage
        SettingsCategory.BACKUP -> R.string.settings_section_backup
        SettingsCategory.ABOUT -> R.string.settings_section_about
    }

/** A short index of the settings pages. Offline Maps also opens from its amount in Storage. */
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onClose: () -> Unit,
    onOpenCategory: (SettingsCategory) -> Unit,
    onOpenOfflineMaps: () -> Unit,
    modifier: Modifier = Modifier,
    onRetrySave: () -> Unit = {},
    onDismissSaveError: () -> Unit = {},
    drive: () -> DriveSyncState = { DriveSyncState() },
    libraryBackup: () -> LibraryBackupState = { LibraryBackupState.Idle }
) {
    // Composable so that each page's lambda is kept between passes, and its row can be left alone.
    @Composable
    fun page(
        category: SettingsCategory,
        summary: @Composable () -> Unit,
        @DrawableRes icon: Int,
        tag: String
    ): MenuItem = MenuItem(category.title, summary, icon, tag) { onOpenCategory(category) }

    SettingsPage(
        category = null,
        onNavigate = onClose,
        saveError = uiState.saveError,
        onRetrySave = onRetrySave,
        onDismissSaveError = onDismissSaveError,
        modifier = modifier
    ) {
        MenuGroup(
            page(
                SettingsCategory.HIKING,
                { MenuSummary(stringResource(R.string.settings_hiking_summary)) },
                OpenHikesIcons.Hiking,
                OpenHikesTestTags.SETTINGS_HIKING
            ),
            page(
                SettingsCategory.NOTIFICATIONS,
                { MenuSummary(stringResource(R.string.settings_notifications_summary)) },
                OpenHikesIcons.Notifications,
                OpenHikesTestTags.SETTINGS_NOTIFICATIONS
            ),
            page(
                SettingsCategory.HEALTH_PHOTOS,
                { MenuSummary(stringResource(R.string.settings_health_photos_summary)) },
                OpenHikesIcons.PhotoLibrary,
                OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS
            )
        )
        MenuGroup(
            offlineMapsItem(uiState.offlineInstalledBytes, onOpenOfflineMaps),
            page(
                SettingsCategory.STORAGE,
                { MenuSummary(stringResource(R.string.settings_storage_summary)) },
                OpenHikesIcons.Storage,
                OpenHikesTestTags.SETTINGS_STORAGE
            ),
            page(
                SettingsCategory.BACKUP,
                { MenuSummary(backupSummary(libraryBackup(), drive())) },
                OpenHikesIcons.FolderZip,
                OpenHikesTestTags.SETTINGS_BACKUP
            )
        )
        MenuGroup(
            page(
                SettingsCategory.ABOUT,
                { MenuSummary(stringResource(R.string.settings_about_summary)) },
                OpenHikesIcons.Info,
                OpenHikesTestTags.SETTINGS_ABOUT
            )
        )
    }
}

/** Built anew on each pass of the menu, so it compares by value: only a row that changed runs again. */
private data class MenuItem(
    @StringRes val title: Int,
    /** A slot, so that a backup getting further runs this text alone. */
    val summary: @Composable () -> Unit,
    @DrawableRes val icon: Int,
    val tag: String,
    val onClick: () -> Unit
)

@Composable
private fun offlineMapsItem(bytes: Long, onClick: () -> Unit) = MenuItem(
    R.string.settings_offline_maps_title,
    { MenuSummary(offlineMapsSummary(bytes)) },
    OpenHikesIcons.Map,
    OpenHikesTestTags.SETTINGS_OFFLINE_MAPS,
    onClick
)

@Composable
@ReadOnlyComposable
private fun backupSummary(backup: LibraryBackupState, drive: DriveSyncState): String = when {
    backup is LibraryBackupState.Running -> backupProgressLabel(backup)
    drive.account != null && drive.status.message != null -> stringResource(requireNotNull(drive.status.message))
    else -> stringResource(R.string.settings_backup_menu_summary)
}

@Composable
private fun MenuGroup(vararg items: MenuItem) {
    // In a narrow split-screen panel, give the label the space the decorative icons would take.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val labelWidth = with(LocalDensity.current) { 108.sp.toDp() }
        val showIcon = maxWidth >= labelWidth + 72.dp
        val showChevron = maxWidth >= labelWidth + 108.dp
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            items.forEachIndexed { index, item ->
                MenuRow(item, index, items.size, showIcon, showChevron)
            }
        }
    }
}

@Composable
private fun MenuRow(item: MenuItem, index: Int, count: Int, showIcon: Boolean, showChevron: Boolean) {
    SegmentedListItem(
        onClick = item.onClick,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        verticalAlignment = Alignment.CenterVertically,
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            leadingContentColor = MaterialTheme.colorScheme.primary
        ),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { role = Role.Button }
            .testTag(item.tag),
        leadingContent = if (showIcon) {
            { Icon(painterResource(item.icon), contentDescription = null) }
        } else {
            null
        },
        supportingContent = item.summary,
        trailingContent = if (showChevron) ({ MenuChevron() }) else null
    ) {
        Text(text = stringResource(item.title), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun MenuSummary(text: String) {
    Text(text = text, style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading))
}

@Composable
private fun MenuChevron() {
    val chevron = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        OpenHikesIcons.ChevronLeft
    } else {
        OpenHikesIcons.ChevronRight
    }
    Icon(painterResource(chevron), contentDescription = null, modifier = Modifier.size(20.dp))
}
