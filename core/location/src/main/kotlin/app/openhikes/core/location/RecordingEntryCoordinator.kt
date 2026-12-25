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
 * A Start waits here for the recording screen, which takes it once ([consumeAutoStartRequest]). The
 * map, tile and launcher shortcut leave one only when Android has to be asked about location first, which that
 * screen does; otherwise they start the recorder themselves. Whoever leaves one whose screen may never
 * come takes it back ([withdrawAutoStart]), or a link that opens the screen later would start it.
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
    private var pendingAutoStartRequest: RecordingAutoStart? = null

    /** Takes the place of one still pending. The answer names this one, for [withdrawAutoStart]. */
    fun requestAutoStart(carrying: RecordingSeed? = null): RecordingAutoStart {
        val request = RecordingAutoStart(seed = carrying)
        pendingAutoStartRequest = request
        pendingAutoStartState.value = true
        return request
    }

    /** Takes the pending auto-start, with the seed it carries, or `null` when none is pending. */
    fun consumeAutoStartRequest(): RecordingAutoStart? {
        if (!pendingAutoStartState.value) return null
        pendingAutoStartState.value = false
        return pendingAutoStartRequest.also { pendingAutoStartRequest = null }
    }

    /** Takes [request] back. One already taken, or replaced by another surface's, changes nothing. */
    fun withdrawAutoStart(request: RecordingAutoStart) {
        if (pendingAutoStartRequest === request) consumeAutoStartRequest()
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

/** One auto-start request, equal to no other, with what it begins with ([seed] is `null` for an ordinary start). */
class RecordingAutoStart internal constructor(val seed: RecordingSeed?)
