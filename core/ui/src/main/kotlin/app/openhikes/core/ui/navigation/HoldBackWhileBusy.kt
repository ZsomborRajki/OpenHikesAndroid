package app.openhikes.core.ui.navigation

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import app.openhikes.core.ui.R

/**
 * Keeps a [HoldsBackRoute] screen open while [isBusy] with work that ends with the screen, such as
 * photos still being attached to a place just saved. The hiker's Back does nothing meanwhile, and a
 * request to go back past the screen ([isBackRequested]) waits: [onBack] carries it out once the
 * work is done, unless it left something to answer ([hasQuestion]), which keeps the screen and lets
 * the request go through [onBackRequestTaken]. A request [onBack] could not carry out, because work
 * had started that [isBusy] does not say yet, is asked again once that work is done.
 *
 * Only an outside request asks about [hasChanges]. The hiker's Back and the screen's own
 * controls keep their normal behavior. Staying consumes the request, discarding passes it on.
 */
@Composable
fun HoldBackWhileBusy(
    isBusy: Boolean,
    hasQuestion: Boolean,
    isBackRequested: Boolean,
    onBack: () -> Unit,
    onBackRequestTaken: () -> Unit,
    hasChanges: Boolean = false
) {
    val requestActive = LocalBackRequestActive.current
    val currentHasQuestion by rememberUpdatedState(hasQuestion)
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnBackRequestTaken by rememberUpdatedState(onBackRequestTaken)
    RouteBackHandler(enabled = isBusy) {}
    val canLeave = isBackRequested && !isBusy
    if (canLeave && !hasQuestion && hasChanges) {
        AlertDialog(
            onDismissRequest = onBackRequestTaken,
            title = { Text(stringResource(R.string.form_discard_changes)) },
            confirmButton = {
                TextButton(onClick = { if (requestActive()) onBack() }) {
                    Text(stringResource(R.string.activity_stop_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = onBackRequestTaken) { Text(stringResource(R.string.form_keep_editing)) }
            }
        )
        return
    }
    // Keyed on the question too: work that starts and stops between two frames changes nothing else.
    LaunchedEffect(isBackRequested, isBusy, hasQuestion) {
        if (canLeave && requestActive()) {
            if (currentHasQuestion) currentOnBackRequestTaken() else currentOnBack()
        }
    }
}
