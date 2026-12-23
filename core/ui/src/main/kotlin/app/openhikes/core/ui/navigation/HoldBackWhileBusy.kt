package app.openhikes.core.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/**
 * Keeps a [HoldsBackRoute] screen open while [isBusy] with work that ends with the screen, such as
 * photos still being attached to a place just saved. The hiker's Back does nothing meanwhile, and a
 * request to go back past the screen ([isBackRequested]) waits: [onBack] carries it out once the
 * work is done, unless it left something to answer ([hasQuestion]), which keeps the screen and lets
 * the request go through [onBackRequestTaken]. A request [onBack] could not carry out, because work
 * had started that [isBusy] does not say yet, is asked again once that work is done.
 */
@Composable
fun HoldBackWhileBusy(
    isBusy: Boolean,
    hasQuestion: Boolean,
    isBackRequested: Boolean,
    onBack: () -> Unit,
    onBackRequestTaken: () -> Unit
) {
    val currentHasQuestion by rememberUpdatedState(hasQuestion)
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnBackRequestTaken by rememberUpdatedState(onBackRequestTaken)
    BackHandler(enabled = isBusy) {}
    // Keyed on the question too: work that starts and stops between two frames changes nothing else.
    LaunchedEffect(isBackRequested, isBusy, hasQuestion) {
        if (isBackRequested && !isBusy) {
            if (currentHasQuestion) currentOnBackRequestTaken() else currentOnBack()
        }
    }
}
