package app.openhikes.wear.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * Runs [onShown] each time the screen comes on screen: once a showing, never again for a
 * recomposition, nor for the activity the system recreates for a configuration change while the
 * screen stays on screen. The home screen offers the walks kept for the phone from here, so each
 * time the hiker opens the app is one ask, and nothing else is.
 */
@Composable
internal fun OnEachShowing(onShown: () -> Unit) {
    val activity = LocalActivity.current
    // Saved with the screen's state, which the system writes after the stop, so the recreated
    // activity knows its start is the same showing.
    var recreating by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { recreating = activity?.isChangingConfigurations == true }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (recreating) recreating = false else onShown()
    }
}
