package app.openhikes.feature.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.components.MotionSensorsDisclosureDialog
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val RowMinHeight = 56.dp
private val RowHorizontalPadding = 16.dp
private val RowVerticalPadding = 12.dp
private val IconSize = 20.dp

/**
 * What a tap on the Motion Sensors row does: while Android still shows its prompt, explain in the
 * app what is read and why ([MotionSensorsDisclosureDialog]) and put the prompt up only if the
 * hiker continues; otherwise open OpenHikes's page in system settings. Android stops showing the
 * prompt after the hiker declines twice, and access once given is withdrawn there too.
 */
@Composable
internal fun rememberMotionSensorsClick(uiState: SettingsUiState, viewModel: SettingsViewModel): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var disclosing by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.onMotionAccessAnswered()
    }
    if (disclosing) {
        MotionSensorsDisclosureDialog(
            onContinue = {
                disclosing = false
                viewModel.onMotionAccessAsked()
                permission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
            },
            onNotNow = { disclosing = false },
            onDismiss = { disclosing = false }
        )
    }
    return {
        val promptShows = !uiState.settings.motionAccessAsked ||
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACTIVITY_RECOGNITION) == true
        if (!uiState.motionSensors.isGranted && promptShows) {
            disclosing = true
        } else {
            openAppSystemSettings(context)
        }
    }
}

private fun openAppSystemSettings(context: Context) {
    val packageUri = Uri.fromParts("package", context.packageName, null)
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        // A phone without the system page leaves the row as it is.
    }
}

/**
 * Auto-Pause's motion sensors: asks for access while OpenHikes may not read the step counter,
 * and opens OpenHikes's page in system settings, where access is withdrawn, once it may.
 */
@Composable
internal fun SettingsMotionSensorsRow(isGranted: Boolean, onClick: () -> Unit) {
    val summary = stringResource(
        if (isGranted) {
            R.string.settings_motion_sensors_summary_allowed
        } else {
            R.string.settings_motion_sensors_summary_not_allowed
        }
    )
    val actionLabel = stringResource(
        if (isGranted) R.string.settings_motion_sensors_open_system_settings else R.string.settings_motion_sensors_allow
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding)
            .testTag(OpenHikesTestTags.MOTION_SENSORS_ROW),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowHorizontalPadding)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_motion_sensors_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (isGranted) {
            Icon(
                painter = painterResource(OpenHikesIcons.OpenInNew),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(IconSize)
            )
        } else {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
