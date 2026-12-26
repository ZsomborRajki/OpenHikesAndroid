package app.openhikes.shell

import app.openhikes.core.common.ControlSaveOutcome
import app.openhikes.core.common.ControlSaves
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.AskedWalkKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val STOP_TIMEOUT_MILLIS = 5_000L

/** Only a started walk offers the switch. An armed trail or a start Android may still refuse does not. */
internal val TrailWalkSessionState.junctionWarningsWalk: AskedWalkKey?
    get() = activeWalkKey?.takeIf { isJunctionWarningsOffered && (isRunning || isPaused) }

/**
 * One switch for the whole map, even after the hiker closes the trail's page. A second tap undoes
 * a pending choice immediately. The walk and watch get the choice only when the engine saves it.
 */
internal class MapJunctionWarnings(
    private val controller: TrailWalkController,
    scope: CoroutineScope,
    applicationScope: CoroutineScope
) {
    private val saves = ControlSaves(applicationScope, mapOf(Unit to ::save))
    private val whileVisible = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS, replayExpirationMillis = 0L)

    val shown: StateFlow<Boolean?> = saves.shownValues.map { it[Unit] }
        .stateIn(scope, whileVisible, null)
    val saveFailed: StateFlow<Boolean> = saves.failedControls.map { it.isNotEmpty() }
        .stateIn(scope, whileVisible, false)

    init {
        scope.launch {
            controller.sessionState.map { it.isJunctionWarningsEnabled }.distinctUntilChanged().collect {
                saves.onStored(Unit, it)
            }
        }
    }

    fun toggle(walk: AskedWalkKey) {
        val session = controller.sessionState.value
        if (session.junctionWarningsWalk != walk) return
        saves.save(Unit, !saves.shownValue(Unit, unreported = session.isJunctionWarningsEnabled))
    }

    fun retry() = saves.retryFailed()

    fun dismiss() = saves.dismissFailures()

    private suspend fun save(enabled: Boolean): ControlSaveOutcome =
        if (controller.setJunctionWarningsEnabled(enabled)) ControlSaveOutcome.SAVED else ControlSaveOutcome.FAILED
}
