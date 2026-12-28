package app.openhikes.feature.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.ui.testing.OpenHikesTestTags

/**
 * The one switch that writes into a store belonging to another app, off until the hiker turns it
 * on. Its summary says what goes and what an edit or a deletion does there; why Health Connect
 * cannot take a hike right now replaces it when that is the case.
 */
@Composable
internal fun SettingsHealthSection(uiState: SettingsUiState, onSavesHikesToHealthConnectChange: (Boolean) -> Unit) {
    val healthConnect = uiState.healthConnect
    SettingsSection(title = stringResource(R.string.settings_section_health)) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_health_connect_title),
            summary = stringResource(uiState.healthConnectSummary),
            checked = uiState.savesHikesToHealthConnect,
            onCheckedChange = onSavesHikesToHealthConnectChange,
            testTag = OpenHikesTestTags.SAVES_HIKES_TO_HEALTH_CONNECT_TOGGLE,
            enabled = healthConnect.availability != HealthConnectAvailability.UNAVAILABLE
        )
    }
}

@get:StringRes
internal val SettingsUiState.healthConnectSummary: Int
    get() = when {
        healthConnect.availability == HealthConnectAvailability.UNAVAILABLE ->
            R.string.settings_health_connect_unavailable_summary
        healthConnect.availability == HealthConnectAvailability.NEEDS_UPDATE ->
            R.string.settings_health_connect_update_summary
        healthConnect.wasDenied ||
            (healthConnect.isLoaded && settings.savesHikesToHealthConnect && !healthConnect.canWriteSessions) ->
            R.string.settings_health_connect_denied_summary
        else -> R.string.settings_health_connect_summary
    }
