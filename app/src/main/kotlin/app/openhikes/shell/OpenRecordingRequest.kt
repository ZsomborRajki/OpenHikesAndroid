package app.openhikes.shell

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingEntryCoordinator
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.settleLaunchRecovery
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.ui.navigation.OpenHikesNavigator
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.quicksettings.PendingQuickSettingsCommand
import app.openhikes.quicksettings.QuickSettingsCommand
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

/** A new tap has to pass validation before it can replace the return held by a form. */
internal class RecordingTileRequests {
    private var held: OpenRecordingRequest? = null

    fun request(target: RecordingTileTarget) = OpenRecordingRequest(target, onHeld = { held = it })

    fun saveTo(outState: Bundle, incoming: OpenRecordingRequest?) {
        incoming?.saveTo(outState)
        held?.saveTo(outState)
    }
}

/** One incoming request, even when two consecutive taps ask for the same screen. */
class OpenRecordingRequest internal constructor(
    private val target: RecordingTileTarget? = null,
    private val onHeld: (OpenRecordingRequest) -> Unit = {}
) {
    internal suspend fun land(controllers: ShellNavControllers, exitSearch: () -> Unit) {
        if (target == null) {
            controllers.returnToOrOpen(RecordingRoute, exitSearch)
        } else if (target.accept()) {
            controllers.returnToOrOpen(RecordingRoute, exitSearch, guard = target)
            if (controllers.navigator.returnGuard === target) onHeld(this)
        } else {
            target.finish(reached = false)
        }
    }

    /** Only an unanswered tile request is replayed. The restored stack gives its new depth. */
    internal fun saveTo(outState: Bundle) {
        val pending = target?.takeIf { it.isPending } ?: return
        outState.putString(COMMAND, pending.command.wireValue)
        outState.putString(SESSION, pending.sessionId)
    }

    internal companion object {
        private const val COMMAND = "recording.pendingTileCommand"
        private const val SESSION = "recording.pendingTileSession"

        fun restoreTile(state: Bundle): PendingQuickSettingsCommand? {
            val command = QuickSettingsCommand.fromWireValue(state.getString(COMMAND))
            val sessionId = state.getString(SESSION)
            return if (command?.needsMatchingRecording == true && !sessionId.isNullOrBlank()) {
                PendingQuickSettingsCommand(0L, command, LiveUpdateActionTarget.Recording(sessionId))
            } else {
                null
            }
        }
    }
}

/** A form may already be asking about unsaved edits when the recording ends elsewhere. */
@Composable
internal fun ObserveRecordingReturn(navigator: OpenHikesNavigator) {
    val target = navigator.returnGuard as? RecordingTileTarget ?: return
    LaunchedEffect(target) {
        target.awaitInvalidation()
        navigator.cancelReturn(target)
    }
}

/** Only a question the recorder can still show may displace a pending search or import. */
internal class RecordingTileTarget(
    val command: QuickSettingsCommand,
    val sessionId: String,
    private val controller: RecordingController,
    private val entry: RecordingEntryCoordinator,
    private val focus: MapFocusGate,
    private val disableAutomaticRecovery: Boolean
) : OpenHikesNavigator.ReturnGuard {
    private val revision = focus.currentRevision()
    private val asksToStop = command == QuickSettingsCommand.STOP_DISCARD_PROMPT

    private var accepted = false
    private var finished = false
    val isPending: Boolean
        get() = !finished && if (accepted) isCurrent() else focus.currentRevision() == revision

    suspend fun accept(): Boolean {
        controller.settleLaunchRecovery(disableAutomaticRecovery)
        val step = if (asksToStop) controller.settledStopDecision(sessionId)?.step else null
        val canAsk = !asksToStop || (step != null && step != RecordingStopStep.END_EMPTY)
        currentCoroutineContext().ensureActive()
        accepted = canAsk && isCurrent() && focus.currentRevision() == revision
        if (accepted) focus.noteChoice()
        return accepted
    }

    override fun finish(reached: Boolean) {
        finished = true
        if (reached && asksToStop && isCurrent()) entry.requestStopPrompt(sessionId)
    }

    suspend fun awaitInvalidation() {
        controller.state.first { !matches(it) }
    }

    override fun isCurrent(): Boolean = matches(controller.state.value)

    private fun matches(state: RecordingSessionState): Boolean = when (command) {
        QuickSettingsCommand.STOP_DISCARD_PROMPT -> state.isStoppable && state.sessionId == sessionId
        QuickSettingsCommand.OPEN_SAVE_RETRY -> state.needsSaveRetry(sessionId)
        else -> false
    }
}
