package app.openhikes.shell

import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.settleLaunchRecovery
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.quicksettings.QuickSettingsCommand
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One incoming request, even when two consecutive taps ask for the same screen. */
class OpenRecordingRequest internal constructor(private val target: RecordingTileTarget? = null) {
    internal suspend fun land(controllers: ShellNavControllers, exitSearch: () -> Unit) {
        if (target == null) {
            controllers.returnToOrOpen(RecordingRoute, exitSearch)
        } else if (target.accept()) {
            controllers.returnToOrOpen(RecordingRoute, exitSearch, whileCurrent = target::isCurrent)
        }
    }
}

/** Only a question the recorder can still show may displace a pending search or import. */
internal class RecordingTileTarget(
    private val command: QuickSettingsCommand,
    private val sessionId: String,
    private val controller: RecordingController,
    private val entry: RecordingEntryCoordinator,
    private val focus: MapFocusGate,
    private val disableAutomaticRecovery: Boolean
) {
    private val revision = focus.currentRevision()
    private val asksToStop = command == QuickSettingsCommand.STOP_DISCARD_PROMPT

    suspend fun accept(): Boolean {
        controller.settleLaunchRecovery(disableAutomaticRecovery)
        val step = if (asksToStop) controller.settledStopDecision(sessionId)?.step else null
        val canAsk = !asksToStop || (step != null && step != RecordingStopStep.END_EMPTY)
        currentCoroutineContext().ensureActive()
        val accepted = canAsk && isCurrent() && focus.currentRevision() == revision
        if (accepted) {
            focus.noteChoice()
            if (asksToStop) entry.requestStopPrompt(sessionId)
        }
        return accepted
    }

    fun isCurrent(): Boolean {
        val state = controller.state.value
        return when (command) {
            QuickSettingsCommand.STOP_DISCARD_PROMPT -> state.isStoppable && state.sessionId == sessionId
            QuickSettingsCommand.OPEN_SAVE_RETRY -> state.needsSaveRetry(sessionId)
            else -> false
        }
    }
}
