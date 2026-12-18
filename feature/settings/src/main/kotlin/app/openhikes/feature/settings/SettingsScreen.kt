package app.openhikes.feature.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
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
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.ElevationCredit
import app.openhikes.core.model.HealthConnectLinks
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherCredit
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.format.legalPages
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
private val TouchTargetMinSize = 48.dp

/**
 * Stateful route composable collecting [SettingsViewModel] state for the settings screen.
 */
@Composable
fun SettingsRoute(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenOfflineMaps: () -> Unit = {},
    onOpenPaywall: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val backupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(LIBRARY_BACKUP_MIME_TYPE)
    ) { uri -> viewModel.onBackupDestinationPicked(uri?.toString()) }
    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> viewModel.onRestoreSourcePicked(uri?.toString()) }
    val healthConnectPermissions = rememberLauncherForActivityResult(
        contract = viewModel.healthConnectPermissionContract,
        onResult = viewModel::onHealthConnectPermissionResult
    )
    LifecycleResumeEffect(Unit) {
        viewModel.onResume()
        onPauseOrDispose {}
    }
    val healthConnectPrompt = uiState.healthConnectPrompt
    LaunchedEffect(healthConnectPrompt) {
        if (healthConnectPrompt == null) return@LaunchedEffect
        when (healthConnectPrompt.kind) {
            HealthConnectPrompt.Kind.REQUEST_PERMISSION -> try {
                healthConnectPermissions.launch(Unit)
            } catch (_: ActivityNotFoundException) {
                viewModel.onHealthConnectPermissionResult(false)
            }
            HealthConnectPrompt.Kind.UPDATE_PROVIDER ->
                runCatching { uriHandler.openUri(HealthConnectLinks.PROVIDER_UPDATE_URL) }
        }
        viewModel.onHealthConnectPromptHandled(healthConnectPrompt.id)
    }

    SettingsScreen(
        uiState = uiState,
        onClose = onClose,
        onDistanceUnitChange = viewModel::onDistanceUnitChange,
        onAutoPauseChange = viewModel::onAutoPauseChange,
        onHikeRemindersChange = viewModel::onHikeRemindersChange,
        onLiveUpdatesChange = viewModel::onLiveUpdatesChange,
        onKeepScreenAwakeChange = viewModel::onKeepScreenAwakeChange,
        onSavePhotosToLibraryChange = viewModel::onSavePhotosToLibraryChange,
        onCommonsPhotosChange = viewModel::onCommonsPhotosChange,
        onRetrySave = viewModel::onRetrySave,
        onDismissSaveError = viewModel::onDismissSaveError,
        onOpenOfflineMaps = onOpenOfflineMaps,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        onBackUpLibrary = { backupLauncher.launch(viewModel.backupFileName()) },
        onRestoreLibrary = { restoreLauncher.launch(LIBRARY_BACKUP_PICKER_TYPES) },
        onDismissLibraryBackupOutcome = viewModel::onDismissLibraryBackupOutcome,
        onClearMapCache = viewModel::onClearMapCache,
        modifier = modifier,
        onSavesHikesToHealthConnectChange = viewModel::onSavesHikesToHealthConnectChange,
        onOpenPro = {
            if (uiState.isProSubscribed) {
                runCatching { uriHandler.openUri(viewModel.manageSubscriptionUrl) }
            } else {
                onOpenPaywall()
            }
        },
        onMotionSensorsClick = rememberMotionSensorsClick(uiState, viewModel)
    )
}

private const val LIBRARY_BACKUP_MIME_TYPE = "application/zip"

/** Providers label zips inconsistently, so the restore picker accepts the common spellings. */
private val LIBRARY_BACKUP_PICKER_TYPES = arrayOf(
    LIBRARY_BACKUP_MIME_TYPE,
    "application/x-zip-compressed",
    "application/x-zip",
    "application/octet-stream"
)

/**
 * Stateless Material 3 Expressive settings screen used in runtime, previews, and tests.
 */
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onClose: () -> Unit,
    onDistanceUnitChange: (DistanceUnit) -> Unit,
    onAutoPauseChange: (Boolean) -> Unit,
    onHikeRemindersChange: (Boolean) -> Unit,
    onLiveUpdatesChange: (Boolean) -> Unit,
    onKeepScreenAwakeChange: (Boolean) -> Unit,
    onSavePhotosToLibraryChange: (Boolean) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenOfflineMaps: () -> Unit = {},
    onRetrySave: () -> Unit = {},
    onDismissSaveError: () -> Unit = {},
    onBackUpLibrary: () -> Unit = {},
    onRestoreLibrary: () -> Unit = {},
    onDismissLibraryBackupOutcome: () -> Unit = {},
    onSavesHikesToHealthConnectChange: (Boolean) -> Unit = {},
    onClearMapCache: () -> Unit = {},
    onCommonsPhotosChange: (Boolean) -> Unit = {},
    onOpenPro: () -> Unit = {},
    onMotionSensorsClick: () -> Unit = {}
) {
    Column(modifier = modifier.fillMaxSize()) {
        SettingsTopBar(onClose = onClose)
        val saveError = uiState.saveError
        if (saveError != null) {
            SettingsSaveErrorBanner(
                saveError = saveError,
                onRetry = onRetrySave,
                onDismiss = onDismissSaveError,
                modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = RowVerticalPadding)
            )
        }
        SettingsPreferenceList(
            uiState = uiState,
            onDistanceUnitChange = onDistanceUnitChange,
            onAutoPauseChange = onAutoPauseChange,
            onHikeRemindersChange = onHikeRemindersChange,
            onLiveUpdatesChange = onLiveUpdatesChange,
            onKeepScreenAwakeChange = onKeepScreenAwakeChange,
            onSavePhotosToLibraryChange = onSavePhotosToLibraryChange,
            onSavesHikesToHealthConnectChange = onSavesHikesToHealthConnectChange,
            onCommonsPhotosChange = onCommonsPhotosChange,
            onOpenOfflineMaps = onOpenOfflineMaps,
            onOpenUrl = onOpenUrl,
            onBackUpLibrary = onBackUpLibrary,
            onRestoreLibrary = onRestoreLibrary,
            onDismissLibraryBackupOutcome = onDismissLibraryBackupOutcome,
            onClearMapCache = onClearMapCache,
            onOpenPro = onOpenPro,
            onMotionSensorsClick = onMotionSensorsClick,
            modifier = Modifier.weight(1f)
        )
    }
}

// One item a section, in screen order: long only because Settings has many sections.
@Suppress("LongMethod")
@Composable
private fun SettingsPreferenceList(
    uiState: SettingsUiState,
    onDistanceUnitChange: (DistanceUnit) -> Unit,
    onAutoPauseChange: (Boolean) -> Unit,
    onHikeRemindersChange: (Boolean) -> Unit,
    onLiveUpdatesChange: (Boolean) -> Unit,
    onKeepScreenAwakeChange: (Boolean) -> Unit,
    onSavePhotosToLibraryChange: (Boolean) -> Unit,
    onSavesHikesToHealthConnectChange: (Boolean) -> Unit,
    onCommonsPhotosChange: (Boolean) -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onBackUpLibrary: () -> Unit,
    onRestoreLibrary: () -> Unit,
    onDismissLibraryBackupOutcome: () -> Unit,
    onClearMapCache: () -> Unit,
    onOpenPro: () -> Unit,
    onMotionSensorsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.SETTINGS_SCREEN),
        contentPadding = PaddingValues(
            start = ScreenHorizontalPadding,
            end = ScreenHorizontalPadding,
            bottom = SectionSpacing
        ),
        verticalArrangement = Arrangement.spacedBy(SectionSpacing)
    ) {
        item(key = "units") {
            SettingsUnitsSection(
                selectedUnit = uiState.settings.distanceUnit,
                onDistanceUnitChange = onDistanceUnitChange
            )
        }
        item(key = "recording") {
            SettingsRecordingSection(
                settings = uiState.settings,
                motionSensors = uiState.motionSensors,
                onAutoPauseChange = onAutoPauseChange,
                onMotionSensorsClick = onMotionSensorsClick,
                onHikeRemindersChange = onHikeRemindersChange,
                onLiveUpdatesChange = onLiveUpdatesChange,
                onKeepScreenAwakeChange = onKeepScreenAwakeChange
            )
        }
        item(key = "health") {
            SettingsHealthSection(
                uiState = uiState,
                onSavesHikesToHealthConnectChange = onSavesHikesToHealthConnectChange
            )
        }
        item(key = "offline_photos") {
            SettingsPhotosSection(
                settings = uiState.settings,
                onSavePhotosToLibraryChange = onSavePhotosToLibraryChange,
                onCommonsPhotosChange = onCommonsPhotosChange
            )
        }
        item(key = "storage") {
            SettingsStorageSection(
                offlineMapsBytes = uiState.offlineInstalledBytes,
                photoBytes = uiState.photoStorageBytes,
                mapCacheBytes = uiState.mapCacheBytes,
                canClearMapCache = uiState.canClearMapCache,
                onOpenOfflineMaps = onOpenOfflineMaps,
                onClearMapCache = onClearMapCache
            )
        }
        item(key = "backup") {
            SettingsLibraryBackupSection(
                state = uiState.libraryBackup,
                hasHikes = uiState.hasHikes,
                onBackUpLibrary = onBackUpLibrary,
                onRestoreLibrary = onRestoreLibrary,
                onDismissOutcome = onDismissLibraryBackupOutcome
            )
        }
        item(key = "pro") {
            SettingsProSection(isSubscribed = uiState.isProSubscribed, onOpenPro = onOpenPro)
        }
        item(key = "about") {
            SettingsAboutSection(
                appVersion = uiState.appVersion,
                onOpenUrl = onOpenUrl
            )
        }
    }
}

@Composable
private fun SettingsTopBar(onClose: () -> Unit) {
    SheetHeader(
        title = stringResource(R.string.settings_title),
        navigation = SheetHeaderNavigation.CLOSE,
        onNavigate = onClose,
        navigationTestTag = OpenHikesTestTags.SETTINGS_CLOSE
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsUnitsSection(selectedUnit: DistanceUnit, onDistanceUnitChange: (DistanceUnit) -> Unit) {
    val metricInteraction = remember { MutableInteractionSource() }
    val imperialInteraction = remember { MutableInteractionSource() }

    SettingsSection(title = stringResource(R.string.settings_section_units)) {
        ButtonGroup(
            overflowIndicator = {},
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            customItem(
                buttonGroupContent = {
                    UnitToggleButton(
                        checked = selectedUnit == DistanceUnit.METRIC,
                        onCheckedChange = { onDistanceUnitChange(DistanceUnit.METRIC) },
                        shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                        interactionSource = metricInteraction,
                        title = stringResource(R.string.settings_unit_metric),
                        detail = stringResource(R.string.settings_unit_metric_detail),
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(metricInteraction)
                            .testTag(OpenHikesTestTags.DISTANCE_UNIT_METRIC)
                    )
                },
                menuContent = {}
            )
            customItem(
                buttonGroupContent = {
                    UnitToggleButton(
                        checked = selectedUnit == DistanceUnit.IMPERIAL,
                        onCheckedChange = { onDistanceUnitChange(DistanceUnit.IMPERIAL) },
                        shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                        interactionSource = imperialInteraction,
                        title = stringResource(R.string.settings_unit_imperial),
                        detail = stringResource(R.string.settings_unit_imperial_detail),
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(imperialInteraction)
                            .testTag(OpenHikesTestTags.DISTANCE_UNIT_IMPERIAL)
                    )
                },
                menuContent = {}
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UnitToggleButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    shapes: androidx.compose.material3.ToggleButtonShapes,
    interactionSource: MutableInteractionSource,
    title: String,
    detail: String,
    modifier: Modifier = Modifier
) {
    ToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        shapes = shapes,
        interactionSource = interactionSource,
        modifier = modifier.defaultMinSize(minHeight = TouchTargetMinSize)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ToggleButtonDefaults.IconSpacing)
        ) {
            Text(text = title, style = MaterialTheme.typography.labelLarge)
            Text(text = detail, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun SettingsRecordingSection(
    settings: UserSettings,
    motionSensors: MotionSensorsSetting,
    onAutoPauseChange: (Boolean) -> Unit,
    onMotionSensorsClick: () -> Unit,
    onHikeRemindersChange: (Boolean) -> Unit,
    onLiveUpdatesChange: (Boolean) -> Unit,
    onKeepScreenAwakeChange: (Boolean) -> Unit
) {
    SettingsSection(title = stringResource(R.string.settings_section_recording)) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_auto_pause_title),
            summary = stringResource(R.string.settings_auto_pause_summary),
            checked = settings.autoPauseEnabled,
            onCheckedChange = onAutoPauseChange,
            testTag = OpenHikesTestTags.AUTO_PAUSE_TOGGLE
        )
        if (motionSensors.isSupported) {
            SectionDivider()
            SettingsMotionSensorsRow(isGranted = motionSensors.isGranted, onClick = onMotionSensorsClick)
        }
        SectionDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.settings_hike_reminders_title),
            summary = stringResource(R.string.settings_hike_reminders_summary),
            checked = settings.hikeRemindersEnabled,
            onCheckedChange = onHikeRemindersChange,
            testTag = OpenHikesTestTags.HIKE_REMINDERS_TOGGLE
        )
        SectionDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.settings_live_updates_title),
            summary = stringResource(R.string.settings_live_updates_summary),
            checked = settings.liveUpdatesEnabled,
            onCheckedChange = onLiveUpdatesChange,
            testTag = OpenHikesTestTags.LIVE_UPDATES_TOGGLE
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

/**
 * *OpenHikes Pro*: the way to the paywall for a hiker who has not subscribed, and to Google Play's
 * page for the subscription for one who has. Drawn whatever Play says and whatever keys the build
 * has, so a subscriber reinstalling can always reach Restore Purchases, and Pro can always be found.
 */
@Composable
internal fun SettingsProSection(isSubscribed: Boolean, onOpenPro: () -> Unit) {
    val title = stringResource(R.string.settings_pro_title)
    val subscribed = stringResource(R.string.settings_pro_subscribed)
    val hint = stringResource(
        if (isSubscribed) R.string.settings_pro_manage_hint else R.string.settings_pro_paywall_hint
    )
    SettingsSection(title = stringResource(R.string.settings_section_subscription)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = LinkMinHeight)
                .clickable(role = Role.Button, onClick = onOpenPro)
                .semantics(mergeDescendants = true) {
                    contentDescription = if (isSubscribed) "$title, $subscribed. $hint" else "$title. $hint"
                }
                .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
                .testTag(OpenHikesTestTags.SETTINGS_PRO_ROW),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Landscape),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(IconSize)
            )
            // "Subscribed" sits under the title, so at large text neither squeezes the other.
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isSubscribed) {
                    Text(
                        text = subscribed,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                painter = painterResource(if (isSubscribed) OpenHikesIcons.OpenInNew else OpenHikesIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(IconSize)
            )
        }
    }
}

@Composable
private fun SettingsAboutSection(appVersion: String, onOpenUrl: (String) -> Unit) {
    // The three documents on openhikes.app, in the language this screen is in.
    val legalPages = legalPages()
    SettingsSection(
        title = stringResource(R.string.settings_section_about),
        footer = stringResource(R.string.settings_about_footer)
    ) {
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
internal fun SettingsSection(title: String, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = RowHorizontalPadding, bottom = SectionHeaderBottomPadding)
                .semantics { heading() }
        )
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
