package app.openhikes.feature.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.LibraryBackupRepository
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.HealthConnectLinks
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherCredit
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.format.legalPages
import app.openhikes.core.ui.link.rememberLinkOpener
import app.openhikes.core.ui.navigation.SettingsCategory
import app.openhikes.core.ui.picker.launchPicker
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ScreenHorizontalPadding = 16.dp
private val SectionSpacing = 20.dp
private val SectionHeaderBottomPadding = 8.dp
private val CardCornerRadius = 24.dp
private val RowMinHeight = 56.dp
private val LinkMinHeight = 52.dp
private val RowHorizontalPadding = 16.dp
private val RowVerticalPadding = 12.dp
private val IconSize = 20.dp

/**
 * Each page uses the menu’s [SettingsViewModel]. Only a page with a permission request launches it.
 */
@Composable
@Suppress("LongMethod") // One argument per screen callback; splitting would only scatter the wiring.
internal fun SettingsCategoryRoute(
    category: SettingsCategory,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenOfflineMaps: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val libraryBackup = viewModel.libraryBackup.collectAsStateWithLifecycle()
    val drive = viewModel.driveSync.state.collectAsStateWithLifecycle()
    if (category == SettingsCategory.BACKUP) DriveConsent(viewModel.driveSync)
    val openLink = rememberLinkOpener()
    val pickers = if (category == SettingsCategory.BACKUP) rememberBackupPickers(viewModel) else null
    if (category == SettingsCategory.HEALTH_PHOTOS) {
        HealthConnectPrompts(
            prompt = uiState.healthConnectPrompt,
            contract = viewModel.healthConnectPermissionContract,
            onAnswered = viewModel::onHealthConnectPermissionResult,
            onHandled = viewModel::onHealthConnectPromptHandled
        )
    }
    LifecycleResumeEffect(category) {
        viewModel.onResume(category)
        onPauseOrDispose {}
    }
    val backgroundTracking = if (category == SettingsCategory.NOTIFICATIONS) {
        BackgroundLocationPrompts(
            prompt = uiState.backgroundLocationPrompt,
            onAnswered = viewModel::onBackgroundLocationResult,
            onHandled = viewModel::onBackgroundLocationPromptHandled
        )
        rememberBackgroundTrackingActions(
            onChange = viewModel::onBackgroundTrailTrackingChange,
            onDisclosureContinue = viewModel::onBackgroundTrackingDisclosureContinue,
            onDisclosureDismiss = viewModel::onBackgroundTrackingDisclosureDismiss
        )
    } else {
        BackgroundTrackingActions()
    }

    SettingsCategoryScreen(
        category = category,
        uiState = uiState,
        onBack = onBack,
        onAutoPauseChange = viewModel::onAutoPauseChange,
        onJunctionWarningsChange = viewModel::onJunctionWarningsChange,
        onHikeRemindersChange = viewModel::onHikeRemindersChange,
        onLiveUpdatesChange = viewModel::onLiveUpdatesChange,
        onKeepScreenAwakeChange = viewModel::onKeepScreenAwakeChange,
        onSavePhotosToLibraryChange = viewModel::onSavePhotosToLibraryChange,
        onCommonsPhotosChange = viewModel::onCommonsPhotosChange,
        onRetrySave = viewModel::onRetrySave,
        onDismissSaveError = viewModel::onDismissSaveError,
        onOpenOfflineMaps = onOpenOfflineMaps,
        onOpenUrl = openLink,
        onBackUpLibrary = pickers?.backUp ?: {},
        onRestoreLibrary = pickers?.restore ?: {},
        onDismissLibraryBackupOutcome = viewModel::onDismissLibraryBackupOutcome,
        drive = { drive.value },
        onConnectDrive = viewModel::onConnectDrive,
        onDisconnectDrive = viewModel.driveSync::disconnect,
        onDeleteRetainedLibrary = viewModel::onDeleteRetainedLibrary,
        onClearMapCache = viewModel::onClearMapCache,
        onAutoSaveTilesChange = viewModel::onAutoSaveTilesChange,
        onDeleteAllKeptTiles = viewModel::onDeleteAllKeptTiles,
        modifier = modifier,
        onSavesHikesToHealthConnectChange = viewModel::onSavesHikesToHealthConnectChange,
        onMotionSensorsClick = if (category == SettingsCategory.HIKING) {
            rememberMotionSensorsClick(uiState, viewModel)
        } else {
            {}
        },
        backgroundTracking = backgroundTracking,
        libraryBackup = { libraryBackup.value }
    )
}

@Composable
private fun HealthConnectPrompts(
    prompt: HealthConnectPrompt?,
    contract: ActivityResultContract<Unit, Boolean>,
    onAnswered: (Boolean) -> Unit,
    onHandled: (Long) -> Unit
) {
    val openLink = rememberLinkOpener()
    val healthConnectPermissions = rememberLauncherForActivityResult(contract, onAnswered)
    LaunchedEffect(prompt) {
        if (prompt == null) return@LaunchedEffect
        when (prompt.kind) {
            HealthConnectPrompt.Kind.REQUEST_PERMISSION -> try {
                healthConnectPermissions.launch(Unit)
            } catch (_: ActivityNotFoundException) {
                onAnswered(false)
            }
            HealthConnectPrompt.Kind.UPDATE_PROVIDER ->
                openLink(HealthConnectLinks.PROVIDER_UPDATE_URL)
        }
        onHandled(prompt.id)
    }
}

private class BackupPickers(val backUp: () -> Unit, val restore: () -> Unit)

@Composable
private fun rememberBackupPickers(viewModel: SettingsViewModel): BackupPickers {
    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(LibraryBackupRepository.MIME_TYPE)
    ) { uri -> viewModel.onBackupDestinationPicked(uri?.toString()) }
    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> viewModel.onRestoreSourcePicked(uri?.toString()) }
    return BackupPickers(
        backUp = {
            backupLauncher.launchPicker(viewModel.backupFileName()) {
                viewModel.onBackupPickerUnavailable(LibraryBackupOperation.BACK_UP)
            }
        },
        restore = {
            restoreLauncher.launchPicker(LibraryBackupRepository.pickerTypes()) {
                viewModel.onBackupPickerUnavailable(LibraryBackupOperation.RESTORE)
            }
        }
    )
}

/**
 * Stateless Material 3 Expressive settings screen used in runtime, previews, and tests.
 */
@Composable
fun SettingsCategoryScreen(
    category: SettingsCategory,
    uiState: SettingsUiState,
    onBack: () -> Unit,
    onAutoPauseChange: (Boolean) -> Unit,
    onHikeRemindersChange: (Boolean) -> Unit,
    onLiveUpdatesChange: (Boolean) -> Unit,
    onKeepScreenAwakeChange: (Boolean) -> Unit,
    onSavePhotosToLibraryChange: (Boolean) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    onJunctionWarningsChange: (Boolean) -> Unit = {},
    onOpenOfflineMaps: () -> Unit = {},
    onRetrySave: () -> Unit = {},
    onDismissSaveError: () -> Unit = {},
    onBackUpLibrary: () -> Unit = {},
    onRestoreLibrary: () -> Unit = {},
    onDismissLibraryBackupOutcome: () -> Unit = {},
    onDeleteRetainedLibrary: () -> Unit = {},
    onSavesHikesToHealthConnectChange: (Boolean) -> Unit = {},
    onClearMapCache: () -> Unit = {},
    onCommonsPhotosChange: (Boolean) -> Unit = {},
    onAutoSaveTilesChange: (Boolean) -> Unit = {},
    onDeleteAllKeptTiles: () -> Unit = {},
    onMotionSensorsClick: () -> Unit = {},
    backgroundTracking: BackgroundTrackingActions = BackgroundTrackingActions(),
    drive: () -> DriveSyncState = { DriveSyncState() },
    onConnectDrive: () -> Unit = {},
    onDisconnectDrive: () -> Unit = {},
    libraryBackup: () -> LibraryBackupState = { LibraryBackupState.Idle }
) {
    SettingsPage(
        category = category,
        onNavigate = onBack,
        saveError = uiState.saveError,
        onRetrySave = onRetrySave,
        onDismissSaveError = onDismissSaveError,
        modifier = modifier
    ) {
        when (category) {
            SettingsCategory.HIKING -> SettingsHikingSection(
                uiState = uiState,
                onAutoPauseChange = onAutoPauseChange,
                onMotionSensorsClick = onMotionSensorsClick,
                onJunctionWarningsChange = onJunctionWarningsChange,
                onKeepScreenAwakeChange = onKeepScreenAwakeChange
            )
            SettingsCategory.NOTIFICATIONS -> SettingsNotificationsSection(
                uiState = uiState,
                onHikeRemindersChange = onHikeRemindersChange,
                onLiveUpdatesChange = onLiveUpdatesChange,
                backgroundTracking = backgroundTracking
            )
            SettingsCategory.HEALTH_PHOTOS -> {
                SettingsHealthSection(uiState, onSavesHikesToHealthConnectChange)
                SettingsPhotosSection(uiState.settings, onSavePhotosToLibraryChange, onCommonsPhotosChange)
            }
            SettingsCategory.STORAGE -> SettingsStorageSection(
                offlineMapsBytes = uiState.offlineInstalledBytes,
                photoBytes = uiState.photoStorageBytes,
                mapCacheBytes = uiState.mapCacheBytes,
                canClearMapCache = uiState.canClearMapCache,
                keptTileBytes = uiState.keptTileBytes,
                hasUnreadTileClaims = uiState.hasUnreadTileClaims,
                keptTilesDeleteFailed = uiState.keptTilesDeleteFailed,
                autoSavesTiles = uiState.settings.autoSaveTilesEnabled,
                actions = SettingsStorageActions(
                    onOpenOfflineMaps = onOpenOfflineMaps,
                    onClearMapCache = onClearMapCache,
                    onAutoSaveTilesChange = onAutoSaveTilesChange,
                    onDeleteAllKeptTiles = onDeleteAllKeptTiles
                )
            )
            SettingsCategory.BACKUP -> SettingsBackupPage(
                uiState = uiState,
                drive = drive(),
                backup = libraryBackup(),
                onConnect = onConnectDrive,
                onDisconnect = onDisconnectDrive,
                onBackUpLibrary = onBackUpLibrary,
                onRestoreLibrary = onRestoreLibrary,
                onDismissOutcome = onDismissLibraryBackupOutcome,
                onDeleteRetainedLibrary = onDeleteRetainedLibrary
            )
            SettingsCategory.ABOUT -> SettingsAboutSection(uiState.appVersion, onOpenUrl)
        }
    }
}

@Composable
private fun SettingsBackupPage(
    uiState: SettingsUiState,
    drive: DriveSyncState,
    backup: LibraryBackupState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onBackUpLibrary: () -> Unit,
    onRestoreLibrary: () -> Unit,
    onDismissOutcome: () -> Unit,
    onDeleteRetainedLibrary: () -> Unit
) {
    SettingsDriveSection(
        state = drive,
        available = uiState.libraryToBackUp != LibraryToBackUp.UNAVAILABLE,
        onConnect = onConnect,
        onDisconnect = onDisconnect
    )
    SettingsLibraryBackupSection(
        state = backup,
        library = uiState.libraryToBackUp,
        onBackUpLibrary = onBackUpLibrary,
        onRestoreLibrary = onRestoreLibrary,
        onDismissOutcome = onDismissOutcome,
        pickerFailure = uiState.backupPickerFailure,
        retainedLibrary = uiState.retainedLibrary,
        onDeleteRetainedLibrary = onDeleteRetainedLibrary
    )
}

@Composable
internal fun SettingsPage(
    category: SettingsCategory?,
    onNavigate: () -> Unit,
    saveError: SettingsSaveError?,
    onRetrySave: () -> Unit,
    onDismissSaveError: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val isMenu = category == null
    Column(modifier = modifier.fillMaxSize()) {
        SheetHeader(
            title = stringResource(category?.title ?: R.string.settings_title),
            navigation = if (isMenu) SheetHeaderNavigation.CLOSE else SheetHeaderNavigation.BACK,
            onNavigate = onNavigate,
            navigationTestTag = if (isMenu) OpenHikesTestTags.SETTINGS_CLOSE else OpenHikesTestTags.SETTINGS_BACK,
            titleTestTag = if (isMenu) OpenHikesTestTags.SETTINGS_SCREEN else null
        )
        if (saveError != null) {
            SettingsSaveErrorBanner(
                saveError = saveError,
                onRetry = onRetrySave,
                onDismiss = onDismissSaveError,
                modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = RowVerticalPadding)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = ScreenHorizontalPadding, end = ScreenHorizontalPadding, bottom = SectionSpacing),
            verticalArrangement = Arrangement.spacedBy(SectionSpacing),
            content = content
        )
    }
}

@Composable
private fun SettingsHikingSection(
    uiState: SettingsUiState,
    onAutoPauseChange: (Boolean) -> Unit,
    onMotionSensorsClick: () -> Unit,
    onJunctionWarningsChange: (Boolean) -> Unit,
    onKeepScreenAwakeChange: (Boolean) -> Unit
) {
    val settings = uiState.settings
    val motionSensors = uiState.motionSensors
    SettingsSection {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_auto_pause_title),
            summary = stringResource(R.string.settings_auto_pause_summary),
            checked = settings.autoPauseEnabled,
            onCheckedChange = onAutoPauseChange,
            testTag = OpenHikesTestTags.AUTO_PAUSE_TOGGLE
        )
        if (motionSensors.isSupported) {
            SectionDivider()
            val tap = MotionSensorsAsk.onTap(motionSensors.isGranted, settings.motionDisclosureAcceptedVersion)
            SettingsMotionSensorsRow(
                isGranted = motionSensors.isGranted,
                onClick = onMotionSensorsClick,
                opensSystemSettings = tap == MotionSensorsAsk.Tap.OPEN_SYSTEM_SETTINGS
            )
        }
        SectionDivider()
        SettingsSwitchRow(
            title = stringResource(CoreUiR.string.sheet_action_junction_warnings),
            summary = stringResource(R.string.settings_junction_warnings_summary),
            checked = settings.junctionWarningsEnabled,
            onCheckedChange = onJunctionWarningsChange,
            testTag = OpenHikesTestTags.JUNCTION_WARNINGS_TOGGLE
        )
        SectionDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.settings_keep_screen_awake_title),
            summary = stringResource(R.string.settings_keep_screen_awake_summary),
            checked = settings.keepScreenAwake,
            onCheckedChange = onKeepScreenAwakeChange,
            testTag = OpenHikesTestTags.KEEP_SCREEN_AWAKE_TOGGLE
        )
    }
}

@Composable
private fun SettingsNotificationsSection(
    uiState: SettingsUiState,
    onHikeRemindersChange: (Boolean) -> Unit,
    onLiveUpdatesChange: (Boolean) -> Unit,
    backgroundTracking: BackgroundTrackingActions
) {
    if (uiState.backgroundTracking.showsDisclosure) {
        BackgroundTrackingDisclosureDialog(
            optionLabel = backgroundTracking.optionLabel,
            onContinue = backgroundTracking.onDisclosureContinue,
            onDismiss = backgroundTracking.onDisclosureDismiss
        )
    }
    val settings = uiState.settings
    SettingsSection {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_hike_reminders_title),
            summary = stringResource(R.string.settings_hike_reminders_summary),
            checked = settings.hikeRemindersEnabled,
            onCheckedChange = onHikeRemindersChange,
            testTag = OpenHikesTestTags.HIKE_REMINDERS_TOGGLE
        )
        if (!uiState.backgroundTracking.notificationsAllowed) {
            NotificationsOffWarning(onOpenNotificationSettings = backgroundTracking.onOpenNotificationSettings)
        }
        SectionDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.settings_live_updates_title),
            summary = stringResource(R.string.settings_live_updates_summary),
            checked = settings.liveUpdatesEnabled,
            onCheckedChange = onLiveUpdatesChange,
            testTag = OpenHikesTestTags.LIVE_UPDATES_TOGGLE
        )
        SectionDivider()
        BackgroundTrailTrackingRows(
            isOn = settings.backgroundTrailTrackingEnabled,
            setting = uiState.backgroundTracking,
            onCheckedChange = backgroundTracking.onChange,
            onOpenAppSettings = backgroundTracking.onOpenAppSettings,
            onOpenNotificationSettings = backgroundTracking.onOpenNotificationSettings
        )
    }
}

@Composable
private fun SettingsPhotosSection(
    settings: UserSettings,
    onSavePhotosToLibraryChange: (Boolean) -> Unit,
    onCommonsPhotosChange: (Boolean) -> Unit
) {
    SettingsSection(title = stringResource(R.string.settings_section_photos)) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_save_photos_title),
            summary = stringResource(R.string.settings_save_photos_summary),
            checked = settings.savePhotosToLibrary,
            onCheckedChange = onSavePhotosToLibraryChange,
            testTag = OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE
        )
        SectionDivider()
        // Photos somebody else took, added to a hike that has none: on until the hiker turns it
        // off. That the line goes to Wikimedia to find them is the privacy policy's to say.
        SettingsSwitchRow(
            title = stringResource(R.string.settings_commons_photos_title),
            summary = stringResource(R.string.settings_commons_photos_summary),
            checked = settings.commonsPhotosEnabled,
            onCheckedChange = onCommonsPhotosChange,
            testTag = OpenHikesTestTags.COMMONS_PHOTOS_TOGGLE
        )
    }
}

@Composable
private fun SettingsAboutSection(appVersion: String, onOpenUrl: (String) -> Unit) {
    // The three documents on openhikes.app, in the language this screen is in.
    val legalPages = legalPages()
    SettingsSection(footer = stringResource(R.string.settings_about_footer)) {
        SettingsLinkRow(
            title = stringResource(R.string.settings_privacy_policy),
            onClick = { onOpenUrl(legalPages.privacyPolicyUrl) },
            testTag = OpenHikesTestTags.PRIVACY_POLICY_LINK
        )
        SectionDivider()
        SettingsLinkRow(
            title = stringResource(R.string.settings_terms),
            onClick = { onOpenUrl(legalPages.termsUrl) },
            testTag = OpenHikesTestTags.TERMS_LINK
        )
        SectionDivider()
        SettingsLinkRow(
            title = stringResource(R.string.settings_support),
            onClick = { onOpenUrl(legalPages.supportUrl) },
            testTag = OpenHikesTestTags.SUPPORT_LINK
        )
        SectionDivider()
        SettingsLinkRow(
            title = stringResource(R.string.settings_elevation_data),
            summary = ElevationCredit.NOTICE,
            onClick = { onOpenUrl(ElevationCredit.PRODUCT_PAGE_URL) },
            testTag = OpenHikesTestTags.ELEVATION_CREDIT_LINK
        )
        SectionDivider()
        SettingsLinkRow(
            title = stringResource(R.string.settings_weather_data),
            summary = WeatherCredit.ATTRIBUTION_NOTICE,
            onClick = { onOpenUrl(WeatherCredit.WEBSITE_URL) },
            testTag = OpenHikesTestTags.WEATHER_CREDIT_LINK
        )
        SectionDivider()
        SettingsLinkRow(
            title = stringResource(R.string.settings_github),
            onClick = { onOpenUrl(LegalLinks.GITHUB_REPOSITORY_URL) },
            testTag = OpenHikesTestTags.PROJECT_GITHUB_LINK
        )
        SectionDivider()
        SettingsInfoRow(
            label = stringResource(R.string.settings_version_label),
            value = appVersion,
            testTag = OpenHikesTestTags.APP_VERSION_ROW
        )
    }
}

@Composable
internal fun SettingsSection(
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = RowHorizontalPadding, bottom = SectionHeaderBottomPadding)
                    .semantics { heading() }
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(CardCornerRadius),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(content = content)
        }
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = RowHorizontalPadding, vertical = SectionHeaderBottomPadding)
            )
        }
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(RowHorizontalPadding))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled
        )
    }
}

@Composable
private fun SettingsLinkRow(title: String, onClick: () -> Unit, testTag: String, summary: String? = null) {
    val openDescription = stringResource(R.string.settings_open_external_link)
    val spoken = if (summary != null) "$title. $summary, $openDescription" else "$title, $openDescription"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = LinkMinHeight)
            .clickable(onClickLabel = openDescription, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = spoken
            }
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (summary != null) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Icon(
            painter = painterResource(OpenHikesIcons.OpenInNew),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(IconSize)
        )
    }
}

@Composable
private fun SettingsInfoRow(label: String, value: String, testTag: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = LinkMinHeight)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun SectionDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(horizontal = RowHorizontalPadding)
    )
}
