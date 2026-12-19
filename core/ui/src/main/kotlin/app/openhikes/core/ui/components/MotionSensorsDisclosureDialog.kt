package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DisclosureButtonMinHeight = 48.dp

/**
 * What OpenHikes reads from the motion sensors while recording with Auto-Pause on, what for
 * (Auto-Pause, and which of two paths the hiker took where GPS dropped out), and that the counts
 * stay on the phone and out of the saved hike: version
 * [app.openhikes.core.model.MotionSensorsDisclosure.CURRENT_VERSION] of the explanation, put
 * up before Android's physical activity prompt and never in its place: only [onContinue], the
 * hiker's own tap, leads to that prompt. [onNotNow] declines and leaves recording exactly as it
 * is; [onDismiss] (Back, or a tap outside) only closes the dialog, which is no answer either way.
 */
@Composable
fun MotionSensorsDisclosureDialog(
    onContinue: () -> Unit,
    onNotNow: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag(OpenHikesTestTags.MOTION_SENSORS_DISCLOSURE),
        icon = { Icon(painter = painterResource(OpenHikesIcons.DirectionsWalk), contentDescription = null) },
        title = { Text(text = stringResource(R.string.motion_sensors_disclosure_title)) },
        text = {
            Text(
                text = stringResource(R.string.motion_sensors_disclosure_body),
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            TextButton(
                onClick = onContinue,
                modifier = Modifier
                    .defaultMinSize(minHeight = DisclosureButtonMinHeight)
                    .testTag(OpenHikesTestTags.MOTION_SENSORS_DISCLOSURE_CONTINUE)
            ) {
                Text(text = stringResource(R.string.motion_sensors_disclosure_continue))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onNotNow,
                modifier = Modifier
                    .defaultMinSize(minHeight = DisclosureButtonMinHeight)
                    .testTag(OpenHikesTestTags.MOTION_SENSORS_DISCLOSURE_NOT_NOW)
            ) {
                Text(text = stringResource(R.string.motion_sensors_disclosure_not_now))
            }
        }
    )
}
