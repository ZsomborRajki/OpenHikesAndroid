package app.openhikes.core.ui.permission

import androidx.lifecycle.SavedStateHandle
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow

/**
 * The tap that waits for Android's answer about precise location, for its screen's view model: what
 * to do once the answer is there. It is kept in saved state, so it outlives an activity recreated
 * while Android's dialog is up, and the app's process ended behind that dialog.
 * [PreciseLocationRequestEffect] asks. [owner] tells one screen's tap from another's.
 */
class PreciseLocationRequests(private val savedState: SavedStateHandle, owner: String) {
    private val requestKey = "preciseLocation:$owner:request"
    private val actionKey = "preciseLocation:$owner:action"

    /** The tap that waits, `null` while none does. Each is new, so none is taken for one just answered. */
    val request: StateFlow<String?> = savedState.getStateFlow(requestKey, null)

    fun ask(action: String) {
        savedState[actionKey] = action
        savedState[requestKey] = UUID.randomUUID().toString()
    }

    /** What waited for the answer that has come, and waits no longer: `null` when nothing did. */
    fun takeAnswered(): String? {
        if (request.value == null) return null
        savedState[requestKey] = null
        return savedState[actionKey]
    }
}
