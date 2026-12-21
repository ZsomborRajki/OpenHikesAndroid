package app.openhikes.feature.hikes

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun HikeGpxLimitDialog(target: HikeGpxLimitPrompt, onChoice: (Boolean) -> Unit) {
    val confirmLabel = when (target) {
        HikeGpxLimitPrompt.SAVE -> R.string.hike_gpx_limit_save_full
        HikeGpxLimitPrompt.SHARE -> R.string.hike_gpx_limit_share_full
    }
    AlertDialog(
        onDismissRequest = { onChoice(false) },
        title = { Text(text = stringResource(R.string.hike_gpx_limit_title)) },
        text = { Text(text = stringResource(R.string.hike_gpx_limit_body)) },
        confirmButton = {
            TextButton(onClick = { onChoice(true) }) {
                Text(text = stringResource(confirmLabel))
            }
        },
        dismissButton = {
            TextButton(onClick = { onChoice(false) }) {
                Text(text = stringResource(R.string.hikes_delete_cancel))
            }
        }
    )
}
