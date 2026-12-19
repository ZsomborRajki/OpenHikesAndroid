package app.openhikes.core.common.motion

import kotlinx.coroutines.flow.StateFlow

/**
 * Whether Android lets OpenHikes read the phone's motion sensors, for Auto-Pause and for telling
 * two paths apart across a GPS gap.
 *
 * The step counter is behind Android's physical activity permission, which the hiker grants in
 * context, after an in-app explanation (from the recording sheet's Motion Sensors chip while a
 * recording with Auto-Pause on is under way, or from the setting), never at launch. Declining
 * it, or a phone without a step counter, leaves Auto-Pause and the saved route on GPS alone.
 * Which uses the hiker agreed to is a setting, not this
 * ([app.openhikes.core.model.MotionSensorsDisclosure]).
 */
interface MotionSensorAccess {
    /** Whether the phone has the step counter motion evidence is read from. */
    val isSupported: Boolean

    /** Whether the hiker allows reading it, as last checked; never on a phone without one. */
    val isGranted: StateFlow<Boolean>

    /** Checks again, once the hiker has answered the system prompt or come back from system settings. */
    fun refresh()
}
