package app.openhikes.feature.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.data.DriveSync
import app.openhikes.core.model.DriveSyncState
import app.openhikes.core.model.DriveSyncStatus
import app.openhikes.core.ui.format.ClockFormat
import app.openhikes.core.ui.format.rememberIs24HourClock
import app.openhikes.core.ui.testing.LibraryStorageTestTags

@Composable
internal fun DriveConsent(sync: DriveSync) {
    val prompt by sync.consent.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        sync.answerConsent(result.data.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    LaunchedEffect(prompt) {
        val request = prompt ?: return@LaunchedEffect
        if (sync.takeConsent(request)) {
            try {
                launcher.launch(IntentSenderRequest.Builder(request).build())
            } catch (_: ActivityNotFoundException) {
                sync.answerConsent(null)
            } catch (_: SecurityException) {
                sync.answerConsent(null)
            }
        }
    }
}

private val DriveSpacing = 8.dp
private val DrivePadding = 16.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsDriveSection(
    state: DriveSyncState,
    available: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    SettingsSection(title = stringResource(R.string.settings_drive_title)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(DrivePadding),
            verticalArrangement = Arrangement.spacedBy(DriveSpacing)
        ) {
            state.account?.let { Text(it.email, style = MaterialTheme.typography.titleMedium) }
            Text(
                stringResource(R.string.settings_drive_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            state.lastSyncedMillis?.let {
                Text(
                    stringResource(
                        R.string.settings_drive_last,
                        ClockFormat.formatDateTime(it, is24Hour = rememberIs24HourClock())
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            state.status.message?.let { message ->
                Text(
                    stringResource(message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = with(MaterialTheme.colorScheme) { if (state.status.busy) primary else error },
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(LibraryStorageTestTags.DRIVE_STATUS)
                )
            }
            if (state.status.busy) LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            DriveActions(state, available, onConnect, onDisconnect)
        }
    }
}

@Composable
private fun DriveActions(state: DriveSyncState, available: Boolean, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    val canSync = available && !state.status.busy && state.status != DriveSyncStatus.DISCONNECT_FAILED
    FlowRow(horizontalArrangement = Arrangement.spacedBy(DriveSpacing)) {
        val connect = Modifier.testTag(LibraryStorageTestTags.CONNECT_DRIVE)
        if (state.account == null || state.status == DriveSyncStatus.RECONNECT) {
            Button(onClick = onConnect, enabled = canSync, modifier = connect) {
                Text(stringResource(R.string.settings_drive_connect), textAlign = TextAlign.Center)
            }
        } else {
            FilledTonalButton(onClick = onConnect, enabled = canSync, modifier = connect) {
                Text(stringResource(R.string.settings_drive_now), textAlign = TextAlign.Center)
            }
        }
        if (state.account != null) {
            TextButton(
                onClick = onDisconnect,
                enabled = state.status != DriveSyncStatus.DISCONNECTING,
                modifier = Modifier.testTag(LibraryStorageTestTags.DISCONNECT_DRIVE)
            ) {
                Text(stringResource(R.string.settings_drive_disconnect), textAlign = TextAlign.Center)
            }
        }
    }
}

private val DriveSyncStatus.busy: Boolean
    get() = this == DriveSyncStatus.CONNECTING ||
        this == DriveSyncStatus.SYNCING ||
        this == DriveSyncStatus.DISCONNECTING

@get:StringRes
internal val DriveSyncStatus.message: Int?
    get() = when (this) {
        DriveSyncStatus.OFF, DriveSyncStatus.SYNCED -> null
        DriveSyncStatus.CONNECTING -> R.string.settings_drive_connecting
        DriveSyncStatus.SYNCING -> R.string.settings_drive_syncing
        DriveSyncStatus.RETRY -> R.string.settings_drive_retry
        DriveSyncStatus.STORAGE_FULL -> R.string.settings_drive_storage_full
        DriveSyncStatus.RECONNECT -> R.string.settings_drive_reconnect
        DriveSyncStatus.LIBRARY_UNAVAILABLE -> R.string.settings_library_unavailable_error
        DriveSyncStatus.UNAVAILABLE -> R.string.settings_drive_unavailable
        DriveSyncStatus.NOT_CONFIGURED -> R.string.settings_drive_not_configured
        DriveSyncStatus.DISCONNECTING -> R.string.settings_drive_disconnecting
        DriveSyncStatus.DISCONNECT_FAILED -> R.string.settings_drive_disconnect_failed
    }
