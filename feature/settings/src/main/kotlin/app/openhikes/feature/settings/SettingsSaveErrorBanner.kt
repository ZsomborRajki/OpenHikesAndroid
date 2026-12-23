package app.openhikes.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ErrorBannerCornerRadius = 24.dp
private val ErrorBannerHorizontalPadding = 16.dp
private val ErrorBannerVerticalPadding = 12.dp
private val ErrorBannerTouchTargetMinSize = 48.dp

@Composable
internal fun SettingsSaveErrorBanner(
    saveError: SettingsSaveError,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(ErrorBannerCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(OpenHikesTestTags.SETTINGS_SAVE_ERROR)
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = ErrorBannerHorizontalPadding,
                vertical = ErrorBannerVerticalPadding
            )
        ) {
            Text(
                text = saveErrorMessage(saveError),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = ErrorBannerTouchTargetMinSize)
                ) {
                    Text(
                        text = stringResource(R.string.settings_save_error_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier
                        .defaultMinSize(minHeight = ErrorBannerTouchTargetMinSize)
                        .testTag(OpenHikesTestTags.SETTINGS_RETRY_SAVE)
                ) {
                    Text(
                        text = stringResource(R.string.settings_save_error_retry),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun saveErrorMessage(saveError: SettingsSaveError): String {
    val failedPreferences = saveError.failedPreferences
    val singlePreference = failedPreferences.singleOrNull()
    return when {
        failedPreferences.isEmpty() -> stringResource(R.string.settings_save_error_message)
        singlePreference != null -> stringResource(
            R.string.settings_save_error_single_message,
            stringResource(singlePreference.titleResId())
        )
        else -> pluralStringResource(
            R.plurals.settings_save_error_multiple_message,
            failedPreferences.size,
            failedPreferences.size
        )
    }
}

@StringRes
private fun SettingsPreference.titleResId(): Int = when (this) {
    SettingsPreference.AUTO_PAUSE -> R.string.settings_auto_pause_title
    SettingsPreference.JUNCTION_WARNINGS -> CoreUiR.string.sheet_action_junction_warnings
    SettingsPreference.HIKE_REMINDERS -> R.string.settings_hike_reminders_title
    SettingsPreference.LIVE_UPDATES -> R.string.settings_live_updates_title
    SettingsPreference.KEEP_SCREEN_AWAKE -> R.string.settings_keep_screen_awake_title
    SettingsPreference.SAVE_PHOTOS_TO_LIBRARY -> R.string.settings_save_photos_title
    SettingsPreference.SAVES_HIKES_TO_HEALTH_CONNECT -> R.string.settings_health_connect_title
    SettingsPreference.COMMONS_PHOTOS -> R.string.settings_commons_photos_title
    SettingsPreference.AUTO_SAVE_TILES -> R.string.settings_auto_save_tiles_title
    SettingsPreference.BACKGROUND_TRAIL_TRACKING -> R.string.settings_background_tracking_title
}
