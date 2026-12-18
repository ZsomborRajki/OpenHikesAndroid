package app.openhikes.core.common.motion

import kotlinx.coroutines.flow.StateFlow

/**
 * Whether OpenHikes may read the phone's motion sensors for Auto-Pause.
 *
 * The step counter is behind Android's physical activity permission, which the hiker grants in
 * context, after an in-app explanation (from the recording sheet's Motion Sensors chip while a
 * recording with Auto-Pause on is under way, or from the setting), never at launch. Declining
 * it, or a phone without a step counter, leaves Auto-Pause on GPS alone.
 */
interface MotionSensorAccess {
    /** Whether the phone has the step counter motion evidence is read from. */
    val isSupported: Boolean

    /** Whether the hiker allows reading it, as last checked; never on a phone without one. */
    val isGranted: StateFlow<Boolean>

    /** Checks again, once the hiker has answered the system prompt or come back from system settings. */
    fun refresh()
}
