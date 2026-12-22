package app.openhikes.core.ui.permission

import androidx.lifecycle.SavedStateHandle
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The tap that waits for Android's answer about precise location, for its screen's view model: what
 * to do once the answer is there, and whether the question is still to be put up.
 * [PreciseLocationRequestEffect] asks.
 *
 * The view model outlives a rotation, a fold or a resize, so a question that is up is not put up
 * again. When the process ends behind Android's dialog, only what the tap wanted is saved: the
 * answer still finds it, but the app never asks again by itself. Without an answer the tap is over.
 *
 * [claimFocus] is called as the question goes up, and what it returns tells whether the hiker still
 * wants what they tapped, or has chosen something else since: then the tap is over too, and a late
 * answer finds nothing.
 */
class PreciseLocationRequests(private val savedState: SavedStateHandle, private val claimFocus: () -> () -> Boolean) {
    private val requestState = MutableStateFlow<String?>(null)
    private var questionsLeft = 0
    private var isStillWanted: () -> Boolean = { true }

    /** The tap that waits, `null` while none does. Each is new, so none is taken for one just answered. */
    val request: StateFlow<String?> = requestState.asStateFlow()

    /** Whether the question is to be put up the next time the screen is in front. */
    internal var isQuestionDue = false
        private set

    fun ask(action: String) {
        savedState[ACTION_KEY] = action
        questionsLeft = MAXIMUM_QUESTIONS
        isStillWanted = { true }
        isQuestionDue = true
        requestState.value = UUID.randomUUID().toString()
    }

    /** What waited for the answer that has come, and waits no longer: `null` when nothing did. */
    fun takeAnswered(): String? {
        val action = savedState.get<String>(ACTION_KEY).takeIf { isStillWanted() }
        forget()
        return action
    }

    /** Whether to put the question up now, which is then no longer due. */
    fun takeQuestion(): Boolean {
        if (!isStillWanted()) forget()
        if (!isQuestionDue) return false
        isQuestionDue = false
        if (questionsLeft == MAXIMUM_QUESTIONS) isStillWanted = claimFocus()
        questionsLeft -= 1
        return true
    }

    /**
     * Android took the question back unanswered. It is due again if the tap still waits, or `false`
     * is returned: a phone that takes it back every time has refused.
     */
    internal fun takeBackQuestion(): Boolean {
        when {
            requestState.value == null || !isStillWanted() -> forget()
            questionsLeft == 0 -> return false
            else -> isQuestionDue = true
        }
        return true
    }

    private fun forget() {
        savedState.remove<String>(ACTION_KEY)
        isStillWanted = { true }
        isQuestionDue = false
        requestState.value = null
    }

    private companion object {
        const val ACTION_KEY = "preciseLocationAction"
        const val MAXIMUM_QUESTIONS = 3
    }
}
