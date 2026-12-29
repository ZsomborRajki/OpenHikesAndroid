package app.openhikes.core.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How saving one change to a control of [ControlSaves] ended. */
enum class ControlSaveOutcome {
    /** Stored, and applied wherever the control takes effect. */
    SAVED,

    /** Not stored; nothing was applied, and the hiker can try again. */
    FAILED,

    /** Not stored because what the control belongs to is gone: there is nothing left to retry. */
    ABANDONED
}

/**
 * Saves a screen's switches one write at a time per control, and keeps the ones that failed so the
 * screen can offer to try again. The hike sheet (Follow This Trail, place Pins), the map (Junction
 * Warnings) and Offline Maps (Extra Detail, Elevation Data, Use the OpenHikes Map) share it.
 *
 * Nothing takes effect before it is stored: each writer applies its change only once the store has
 * it, and reports [ControlSaveOutcome.FAILED] otherwise. The newest request for a control wins: one
 * still queued behind a newer tap is dropped, and the reply to an older write neither raises nor
 * clears the failure that the newer one decides. Failures are state ([failedControls]), not events,
 * so a screen that rotates still shows them.
 *
 * [shownValues] and [shownValue] tell what each switch shows: the value asked for while its write is
 * under way, so the switch moves under the hiker's finger at once and a second tap during a slow
 * write undoes the first, and else the value [onStored] last reported. What the control drives
 * follows the stored value only. Both come from the one state that also decides when the asked-for
 * value stops showing, so a switch never shows an older value than the one asked for: a screen that
 * read the stored value from its own subscription could hear of the save after this class did, and
 * show the old value for a moment once the asked-for one stopped showing. A screen reads its stored
 * value only for a control this class has neither a request nor a report for yet.
 *
 * Writes run in [scope]. Give it the application's scope, not the screen's, so the hiker's last
 * choice is still stored when the screen closes while a write is queued or under way. A failure that
 * lands after the screen has closed has nobody to tell; the switch shows what is stored the next
 * time the screen opens.
 */
class ControlSaves<C : Any>(
    private val scope: CoroutineScope,
    private val writers: Map<C, suspend (Boolean) -> ControlSaveOutcome> = emptyMap(),
    controls: Set<C> = writers.keys
) {
    private data class Request(
        val token: Long,
        val enabled: Boolean,
        val write: suspend (Boolean) -> ControlSaveOutcome,
        val saved: Boolean = false
    )

    private data class State<C>(
        val nextToken: Long = 0L,
        val requests: Map<C, Request> = emptyMap(),
        val stored: Map<C, Boolean> = emptyMap(),
        val lastSave: Map<C, Long> = emptyMap(),
        val failures: Map<C, Request> = emptyMap()
    )

    private val locks = controls.associateWith { Mutex() }
    private val state = MutableStateFlow(State<C>())

    /** Request tokens are local to this instance. A new failure of the same switch gets a new token. */
    val failedRequests: Flow<Map<C, Long>> = state.map { current ->
        current.failures.mapValues { it.value.token }
    }.distinctUntilChanged()

    /** The controls whose latest change failed to save. */
    val failedControls: Flow<Set<C>> = state.map { it.failures.keys.toSet() }.distinctUntilChanged()

    /**
     * What each control's switch shows: the value last asked for, until its write fails or the stored
     * value catches up with it, else the value last reported stored. A control with neither is left
     * out.
     */
    val shownValues: Flow<Map<C, Boolean>> = state.map { it.shown() }.distinctUntilChanged()

    /** The last confirmed value from the store or a completed save, never a pending tap. */
    fun storedValue(control: C): Flow<Boolean?> = state.map { it.stored[control] }.distinctUntilChanged()

    /** What [control]'s switch shows now (see [shownValues]), or [unreported] when there is nothing to tell. */
    fun shownValue(control: C, unreported: Boolean): Boolean = state.value.shown()[control] ?: unreported

    /**
     * Tells which value is stored now. A saved request stops overriding the switch once the store
     * says the same, so the switch never flickers back while the stored value is on its way.
     */
    fun onStored(control: C, enabled: Boolean) {
        state.update { it.withStored(control, enabled, freshRead = false) }
    }

    private fun State<C>.withStored(control: C, enabled: Boolean, freshRead: Boolean): State<C> {
        val request = requests[control]
        val settled = request != null && request.saved && (freshRead || request.enabled == enabled)
        return copy(
            stored = stored + (control to enabled),
            requests = if (settled) requests - control else requests
        )
    }

    /**
     * Collects a cold flow that reads the current value on each subscription. Use this instead of
     * [onStored] for a store that can deliver queued snapshots. After On → Off → On, the original
     * On can look like confirmation of the second save while Off is still on its way. Restart the
     * read after each save and reject old deliveries even before cancellation reaches the reader.
     * The new read is authoritative even if another screen has already changed the value again.
     */
    suspend fun observeStored(control: C, values: Flow<Boolean>) {
        state.map { it.lastSave[control] }.distinctUntilChanged().collectLatest { token ->
            values.collect { enabled ->
                state.update { current ->
                    if (current.lastSave[control] != token) return@update current
                    current.withStored(control, enabled, freshRead = true)
                }
            }
        }
    }

    /** A tap can supply its own writer to retain the rendered target through queueing and retries. */
    fun save(control: C, enabled: Boolean, write: suspend (Boolean) -> ControlSaveOutcome = writers.getValue(control)) {
        enqueue(control, enabled, write, retryToken = null)
    }

    private fun enqueue(
        control: C,
        enabled: Boolean,
        write: suspend (Boolean) -> ControlSaveOutcome,
        retryToken: Long?
    ) {
        require(control in locks) { "No writer for $control" }
        var token = 0L
        state.update { current ->
            if (retryToken != null && current.failures[control]?.token != retryToken) return
            token = current.nextToken + 1
            current.copy(
                nextToken = token,
                requests = current.requests + (control to Request(token, enabled, write)),
                failures = current.failures - control
            )
        }
        scope.launch {
            locks.getValue(control).withLock {
                if (state.value.requests[control]?.token != token) return@withLock
                val outcome = try {
                    write(enabled)
                } catch (cancelled: CancellationException) {
                    // A cancelled write stored nothing: the switch goes back to what is stored.
                    finish(control, token, enabled, ControlSaveOutcome.ABANDONED)
                    throw cancelled
                }
                finish(control, token, enabled, outcome)
            }
        }
    }

    /** Saves again every change that failed, each with the value the hiker asked for. */
    fun retryFailed() {
        for ((control, failed) in state.value.failures) {
            enqueue(control, failed.enabled, failed.write, failed.token)
        }
    }

    /** Act only on the failed request the hiker saw, even if a newer tap has already failed. */
    fun retryFailure(control: C, token: Long) {
        val failed = state.value.failures[control] ?: return
        enqueue(control, failed.enabled, failed.write, token)
    }

    fun dismissFailure(control: C, token: Long) {
        state.update { current ->
            if (current.failures[control]?.token != token) return@update current
            current.copy(failures = current.failures - control)
        }
    }

    fun dismissFailures() {
        state.update { it.copy(failures = emptyMap()) }
    }

    /** Forgets the failure of [control] alone, for one that no longer has anything to retry. */
    fun dismissFailure(control: C) {
        state.update { it.copy(failures = it.failures - control) }
    }

    /** Forgets the failure of [control] only if it was a failure to save [enabled]. */
    fun dismissFailure(control: C, enabled: Boolean) {
        state.update { current ->
            if (current.failures[control]?.enabled == enabled) {
                current.copy(failures = current.failures - control)
            } else {
                current
            }
        }
    }

    private fun State<C>.shown(): Map<C, Boolean> = stored + requests.mapValues { it.value.enabled }

    private fun finish(control: C, token: Long, enabled: Boolean, outcome: ControlSaveOutcome) {
        state.update { current ->
            val request = current.requests[control]
            // A newer tap still owns the switch and any failure, but a completed write has
            // changed the store and engine even if the next write will try to undo it.
            if (request?.token != token && outcome != ControlSaveOutcome.SAVED) return@update current
            when (outcome) {
                ControlSaveOutcome.SAVED -> {
                    current.copy(
                        stored = current.stored + (control to enabled),
                        lastSave = current.lastSave + (control to token),
                        requests = when {
                            request?.token != token -> current.requests
                            current.stored[control] == enabled -> current.requests - control
                            else -> current.requests + (control to request.copy(saved = true))
                        }
                    )
                }
                ControlSaveOutcome.FAILED -> current.copy(
                    requests = current.requests - control,
                    failures = current.failures + (control to checkNotNull(request))
                )
                ControlSaveOutcome.ABANDONED -> current.copy(requests = current.requests - control)
            }
        }
    }
}
