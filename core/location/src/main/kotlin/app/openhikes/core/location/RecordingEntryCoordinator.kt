package app.openhikes.core.location

import app.openhikes.core.model.RecordingSeed
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates one-shot entry actions when entering the recording screen from map controls,
 * home screen widgets, launcher shortcuts, Assistant links, or the Quick Settings tile.
 *
 * Two kinds of Stop arrive here. [requestStopPrompt] comes from a trusted surface (the Quick
 * Settings tile) and behaves exactly like the screen's own Stop button, ending a recording with
 * nothing in it at once. [requestStopQuestion] comes from an exported `openhikes://` link that any
 * app can send, so it only ever puts Stop's question on screen: a recording with nothing to ask
 * about is left running for the hiker to stop by hand.
 */
@Singleton
class RecordingEntryCoordinator @Inject constructor() {
    private val pendingAutoStartState = MutableStateFlow(false)
    private val pendingStopPromptState = MutableStateFlow(false)
    private val pendingStopQuestionState = MutableStateFlow(false)

    val pendingAutoStart: StateFlow<Boolean> = pendingAutoStartState.asStateFlow()
    val pendingStopPrompt: StateFlow<Boolean> = pendingStopPromptState.asStateFlow()
    val pendingStopQuestion: StateFlow<Boolean> = pendingStopQuestionState.asStateFlow()

    @Volatile
    private var pendingAutoStartSeed: RecordingSeed? = null

    fun requestAutoStart(carrying: RecordingSeed? = null) {
        pendingAutoStartSeed = carrying
        pendingAutoStartState.value = true
    }

    fun consumeAutoStart(): Boolean = consumeAutoStartRequest() != null

    /** Takes the pending auto-start, with the seed it carries, or `null` when none is pending. */
    fun consumeAutoStartRequest(): RecordingAutoStart? {
        if (!pendingAutoStartState.value) return null
        pendingAutoStartState.value = false
        return RecordingAutoStart(seed = pendingAutoStartSeed).also { pendingAutoStartSeed = null }
    }

    fun requestStopPrompt() {
        pendingStopPromptState.value = true
    }

    fun consumeStopPrompt(): Boolean {
        val current = pendingStopPromptState.value
        if (current) {
            pendingStopPromptState.value = false
        }
        return current
    }

    fun requestStopQuestion() {
        pendingStopQuestionState.value = true
    }

    fun consumeStopQuestion(): Boolean {
        val current = pendingStopQuestionState.value
        if (current) {
            pendingStopQuestionState.value = false
        }
        return current
    }
}

/** One auto-start request, with what it begins with ([seed] is `null` for an ordinary start). */
data class RecordingAutoStart(val seed: RecordingSeed?)
