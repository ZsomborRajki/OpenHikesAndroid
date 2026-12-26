package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.ui.haptics.HapticsEffect
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import kotlinx.coroutines.flow.Flow

/**
 * The permanent map and confirmed changes to a recording or walk can outlive any one sheet.
 * A pause can come from the map, notification, Quick Settings tile or watch. Play it once while
 * the app is visible. Both streams take a fresh baseline on start so coming back or rotating
 * never plays an earlier gesture or a change made while the app was in the background.
 *
 * [LocalHapticFeedback] uses the window's view and respects the system touch feedback setting
 * without a `VIBRATE` permission. Tests supply their own to count what played.
 */
@Composable
internal fun ShellHapticsEffect(activity: Flow<ActivityHaptic>, interactions: Flow<InteractionHaptic>) {
    HapticsEffect(activity) { it.feedbackType }
    InteractionHapticsEffect(interactions)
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
