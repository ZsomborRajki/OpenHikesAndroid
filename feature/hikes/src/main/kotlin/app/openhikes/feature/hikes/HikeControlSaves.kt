package app.openhikes.feature.hikes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A switch in the hike sheet whose change is saved before it takes effect. */
enum class HikeControl {
    FOLLOW_TRAIL,
    JUNCTION_WARNINGS,
    PLACE_PINS
}

/** The buttons of the banner about a switch that did not save. */
enum class HikeControlSaveAction {
    RETRY,
    DISMISS
}

/** How saving one change to a [HikeControl] ended. */
internal enum class HikeControlSaveOutcome {
    /** Stored, and applied to the walk or the map. */
    SAVED,

    /** Not stored; nothing was applied, and the hiker can try again. */
    FAILED,

    /** Not stored because the hike was deleted meanwhile: there is nothing left to retry. */
    HIKE_GONE
}

/**
 * Saves the hike sheet's switches (Follow This Trail, Junction Warnings and place Pins) one write
 * at a time per control, and keeps the ones that failed so the sheet can offer to try again.
 *
 * The switch moves under the hiker's finger at once: while a change is being saved it shows the
 * value asked for ([requestedValues]), so a second tap during a slow write asks for the opposite
 * of the first and the last tap wins. Nothing takes effect before it is stored: the walk engine,
 * the walk notification, the widget, the watch and the map pins follow the stored value only. A
 * failed save puts the switch back on what is stored. The newest request for a control wins: one
 * still queued behind a newer tap is dropped, and the reply to an older write neither raises nor
 * clears the failure that the newer one decides.
 *
 * Writes run in the application's scope, not the screen's, so the hiker's last choice is still
 * stored, and the engine told, when the sheet closes while a write is queued or under way. A
 * failure that lands after the sheet has closed has nobody to tell; the switch shows what is
 * stored the next time the hike opens.
 */
internal class HikeControlSaves(
    private val scope: CoroutineScope,
    private val writers: Map<HikeControl, suspend (enabled: Boolean) -> HikeControlSaveOutcome>
) {
    private data class Request(val token: Long, val enabled: Boolean, val saved: Boolean = false)

    private data class State(
        val nextToken: Long = 0L,
        val requests: Map<HikeControl, Request> = emptyMap(),
        val stored: Map<HikeControl, Boolean> = emptyMap(),
        val failedValues: Map<HikeControl, Boolean> = emptyMap()
    )

    private val locks = HikeControl.entries.associateWith { Mutex() }
    private val state = MutableStateFlow(State())

    /** The controls whose latest change failed to save. */
    val failedControls: Flow<Set<HikeControl>> = state.map { it.failedValues.keys.toSet() }.distinctUntilChanged()

    /**
     * What each switch should show instead of the stored value: the value last asked for, until
     * its write fails or the stored value catches up with it.
     */
    val requestedValues: Flow<Map<HikeControl, Boolean>> =
        state.map { current -> current.requests.mapValues { it.value.enabled } }.distinctUntilChanged()

    /** The value the switch shows now, given the stored one. */
    fun shownValue(control: HikeControl, stored: Boolean): Boolean = state.value.requests[control]?.enabled ?: stored

    /**
     * Tells which value is stored now. A saved request stops overriding the switch once the store
     * says the same, so the switch never flickers back while the stored value is on its way.
     */
    fun onStored(control: HikeControl, enabled: Boolean) {
        state.update { current ->
            val request = current.requests[control]
            val settled = request != null && request.saved && request.enabled == enabled
            current.copy(
                stored = current.stored + (control to enabled),
                requests = if (settled) current.requests - control else current.requests
            )
        }
    }

    fun save(control: HikeControl, enabled: Boolean) {
        var token = 0L
        state.update { current ->
            token = current.nextToken + 1
            current.copy(
                nextToken = token,
                requests = current.requests + (control to Request(token, enabled)),
                failedValues = current.failedValues - control
            )
        }
        scope.launch {
            locks.getValue(control).withLock {
                if (!isLatest(control, token)) return@withLock
                val outcome = writers.getValue(control)(enabled)
                finish(control, token, enabled, outcome)
            }
        }
    }

    /** Saves again every change that failed, each with the value the hiker asked for. */
    fun retryFailed() {
        for ((control, enabled) in state.value.failedValues) {
            save(control, enabled)
        }
    }

    fun dismissFailures() {
        state.update { it.copy(failedValues = emptyMap()) }
    }

    private fun isLatest(control: HikeControl, token: Long): Boolean = state.value.requests[control]?.token == token

    private fun finish(control: HikeControl, token: Long, enabled: Boolean, outcome: HikeControlSaveOutcome) {
        state.update { current ->
            val request = current.requests[control]
            if (request?.token != token) return@update current
            when (outcome) {
                HikeControlSaveOutcome.SAVED -> {
                    val caughtUp = current.stored[control] == enabled
                    current.copy(
                        requests = if (caughtUp) {
                            current.requests - control
                        } else {
                            current.requests + (control to request.copy(saved = true))
                        }
                    )
                }
                HikeControlSaveOutcome.FAILED -> current.copy(
                    requests = current.requests - control,
                    failedValues = current.failedValues + (control to enabled)
                )
                HikeControlSaveOutcome.HIKE_GONE -> current.copy(requests = current.requests - control)
            }
        }
    }
}
