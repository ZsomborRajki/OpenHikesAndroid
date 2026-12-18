package app.openhikes.core.ui.components

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * Whether a service that works the screen for the hiker is on: a screen reader such as TalkBack,
 * which explores by touch, or Switch Access, which listens to the switches as keys. Either one
 * turns a tap on a photo into an action on it, and the hiker using it may not see what a tap
 * took away, so a screen that would clear its controls on a tap keeps them up while this is true.
 *
 * Follows the services as they are turned on and off. Screens take the answer as a parameter, so
 * their tests choose it rather than reading the device's settings.
 */
@Composable
fun rememberAssistiveServiceOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.assistiveServiceOn() == true) }
    DisposableEffect(manager) {
        if (manager == null) return@DisposableEffect onDispose {}
        val stateListener = AccessibilityManager.AccessibilityStateChangeListener { on = manager.assistiveServiceOn() }
        val touchListener = AccessibilityManager.TouchExplorationStateChangeListener {
            on = manager.assistiveServiceOn()
        }
        val servicesListener = AccessibilityManager.AccessibilityServicesStateChangeListener {
            on = manager.assistiveServiceOn()
        }
        manager.addAccessibilityStateChangeListener(stateListener)
        manager.addTouchExplorationStateChangeListener(touchListener)
        manager.addAccessibilityServicesStateChangeListener(servicesListener)
        on = manager.assistiveServiceOn()
        onDispose {
            manager.removeAccessibilityStateChangeListener(stateListener)
            manager.removeTouchExplorationStateChangeListener(touchListener)
            manager.removeAccessibilityServicesStateChangeListener(servicesListener)
        }
    }
    return on
}

/**
 * TalkBack shows as touch exploration. Switch Access has no such state of its own, but it is made
 * to filter key events, since a switch is a key (it declares capabilities 41 on an API 36 Pixel
 * image, the key filter among them), which services that only read the screen, such as a password
 * manager, are not.
 */
private fun AccessibilityManager.assistiveServiceOn(): Boolean = isEnabled &&
    (
        isTouchExplorationEnabled ||
            getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { service ->
                service.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS != 0
            }
        )
