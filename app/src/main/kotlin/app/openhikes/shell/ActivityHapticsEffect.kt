package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.openhikes.core.model.ActivityHaptic
import kotlinx.coroutines.flow.Flow

/**
 * Plays confirmed recording and walk changes through Compose's [LocalHapticFeedback], drawing
 * nothing and reading no state into the composition that hosts it.
 *
 * It stands once at the shell's root rather than on the recording or hike screen, because the map
 * controls, the notification, the Quick Settings tile and the watch change either from anywhere,
 * and a Pause should feel the same whichever of them asked. It plays only while the app is started:
 * each start collects [haptics] afresh, and that takes what is true then as its baseline, so
 * returning to the app, a rotation, or a relaunch never replays what changed in between. A change
 * made from the tile, the notification or the watch is felt when the app is on screen, and not at
 * all when it is in the background, where buzzing for a change the hiker made somewhere else, or
 * minutes late, would say nothing they don't already know.
 *
 * [LocalHapticFeedback] performs through the window's view, which honours the system's touch
 * feedback setting and needs no `VIBRATE` permission; tests provide their own to count what played.
 */
@Composable
internal fun ActivityHapticsEffect(haptics: Flow<ActivityHaptic>) {
    val feedback = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(haptics, feedback, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            haptics.collect { haptic -> feedback.performHapticFeedback(haptic.feedbackType) }
        }
    }
}

/**
 * The platform's own words for each moment, all available on Android 15: start and stop for a
 * walk beginning, resuming, pausing and being thrown away, confirm for one that was kept, reject
 * for one that could not change, and a light tick for the first fix, which arrives on its own
 * seconds after the tap and should not read as a second start.
 */
internal val ActivityHaptic.feedbackType: HapticFeedbackType
    get() = when (this) {
        ActivityHaptic.BEGAN, ActivityHaptic.RESUMED -> HapticFeedbackType.ToggleOn
        ActivityHaptic.PAUSED, ActivityHaptic.DISCARDED -> HapticFeedbackType.ToggleOff
        ActivityHaptic.TRACKING_BEGAN -> HapticFeedbackType.SegmentTick
        ActivityHaptic.SAVED -> HapticFeedbackType.Confirm
        ActivityHaptic.FAILED -> HapticFeedbackType.Reject
    }
