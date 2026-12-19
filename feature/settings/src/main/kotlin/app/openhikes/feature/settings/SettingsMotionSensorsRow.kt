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
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.ui.components.MotionSensorsDisclosureDialog
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val RowMinHeight = 56.dp
private val RowHorizontalPadding = 16.dp
private val RowVerticalPadding = 12.dp
private val IconSize = 20.dp

/**
 * What a tap on the Motion Sensors row does: until OpenHikes may read the step counter, explain in
 * the app what is read and why ([MotionSensorsDisclosureDialog]) and put Android's prompt up only if
 * the hiker continues; once it may, open OpenHikes's page in system settings, where access is
 * withdrawn. A hiker who allowed access after an earlier explanation is shown this one, and their
 * Continue is their agreement to it, with no prompt. See [MotionSensorsAsk] for when the prompt
 * falls back to that page.
 */
@Composable
internal fun rememberMotionSensorsClick(uiState: SettingsUiState, viewModel: SettingsViewModel): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var disclosing by rememberSaveable { mutableStateOf(false) }
    var promptMayNotShow by rememberSaveable { mutableStateOf(false) }
    val rationale = { activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACTIVITY_RECOGNITION) == true }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.onMotionAccessAnswered()
        if (MotionSensorsAsk.opensSystemSettingsAfterPrompt(granted, promptMayNotShow, rationale())) {
            openAppSystemSettings(context)
        }
        promptMayNotShow = false
    }
    if (disclosing) {
        MotionSensorsDisclosureDialog(
            onContinue = {
                disclosing = false
                promptMayNotShow = MotionSensorsAsk.promptMayNotShow(uiState.settings.motionAccessAsked, rationale())
                viewModel.onMotionAccessAsked()
                if (!uiState.motionSensors.isGranted) permission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
            },
            onNotNow = { disclosing = false },
            onDismiss = { disclosing = false }
        )
    }
    return {
        val accepted = uiState.settings.motionDisclosureAcceptedVersion
        when (MotionSensorsAsk.onTap(uiState.motionSensors.isGranted, accepted)) {
            MotionSensorsAsk.Tap.DISCLOSE -> disclosing = true
            MotionSensorsAsk.Tap.OPEN_SYSTEM_SETTINGS -> openAppSystemSettings(context)
        }
    }
}

/**
 * When the Motion Sensors row asks and when it sends the hiker to system settings.
 *
 * Android stops showing its prompt after the hiker declines it twice, and nothing tells the app
 * whether the prompt was never shown or has stopped showing: both read as no rationale. OpenHikes's
 * own record that it asked ([app.openhikes.core.model.UserSettings.motionAccessAsked]) is set by
 * Not Now on the recording screen too, without Android's prompt ever going up, so it cannot decide
 * on its own whether the prompt will show. So the row always explains and asks while access is
 * missing, and only an ask that comes straight back refused, where the prompt may not have shown,
 * opens system settings, where access can still be given.
 */
internal object MotionSensorsAsk {
    enum class Tap {
        DISCLOSE,
        OPEN_SYSTEM_SETTINGS
    }

    /**
     * Explains while access is missing, or while the hiker has yet to agree to the explanation as
     * it is now ([acceptedVersion], see [MotionSensorsDisclosure]); otherwise opens system settings.
     */
    fun onTap(isGranted: Boolean, acceptedVersion: Int = MotionSensorsDisclosure.CURRENT_VERSION): Tap = when {
        isGranted && !MotionSensorsDisclosure.isOutdated(acceptedVersion) -> Tap.OPEN_SYSTEM_SETTINGS
        else -> Tap.DISCLOSE
    }

    /**
     * Before the ask: Android may refuse without showing its prompt, because OpenHikes asked before
     * and Android gives no rationale (the hiker declined twice, or never saw the prompt at all).
     */
    fun promptMayNotShow(askedBefore: Boolean, rationaleBefore: Boolean): Boolean = askedBefore && !rationaleBefore

    /**
     * After the ask: refused, with the prompt possibly not shown and still no rationale, so the
     * hiker can only allow access in system settings. A first decline leaves a rationale, and a
     * decline after one did is the hiker's own second answer, so neither opens anything.
     */
    fun opensSystemSettingsAfterPrompt(granted: Boolean, promptMayNotShow: Boolean, rationaleAfter: Boolean): Boolean =
        !granted && promptMayNotShow && !rationaleAfter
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
 * The motion sensors: asks for access while OpenHikes may not read the step counter, and opens
 * OpenHikes's page in system settings, where access is withdrawn, once it may. The trailing action
 * says what a tap does ([opensSystemSettings]), which for a hiker yet to agree to the explanation
 * as it is now is to show it. The summary says what is read now: nothing, both uses, or, for a
 * hiker who allowed access when the explanation named Auto-Pause alone, Auto-Pause's use alone and
 * what agreeing would add.
 */
@Composable
internal fun SettingsMotionSensorsRow(
    isGranted: Boolean,
    onClick: () -> Unit,
    opensSystemSettings: Boolean = isGranted
) {
    val summary = stringResource(
        when {
            !isGranted -> R.string.settings_motion_sensors_summary_not_allowed
            opensSystemSettings -> R.string.settings_motion_sensors_summary_allowed
            else -> R.string.settings_motion_sensors_summary_auto_pause_only
        }
    )
    val actionLabel = stringResource(
        if (opensSystemSettings) {
            R.string.settings_motion_sensors_open_system_settings
        } else {
            R.string.settings_motion_sensors_allow
        }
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
        if (opensSystemSettings) {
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
