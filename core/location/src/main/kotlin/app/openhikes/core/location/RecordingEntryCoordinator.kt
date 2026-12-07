package app.openhikes.core.location

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates one-shot entry actions when entering the recording screen from map controls,
 * home screen widgets, or the Quick Settings tile.
 */
@Singleton
class RecordingEntryCoordinator @Inject constructor() {
    private val pendingAutoStartState = MutableStateFlow(false)
    private val pendingStopPromptState = MutableStateFlow(false)

    val pendingAutoStart: StateFlow<Boolean> = pendingAutoStartState.asStateFlow()
    val pendingStopPrompt: StateFlow<Boolean> = pendingStopPromptState.asStateFlow()

    fun requestAutoStart() {
        pendingAutoStartState.value = true
    }

    fun consumeAutoStart(): Boolean {
        val current = pendingAutoStartState.value
        if (current) {
            pendingAutoStartState.value = false
        }
        return current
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
}
