package app.openhikes.core.location

import app.openhikes.core.model.RecordingFailure
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Carries each start a hiker asked for through to its end: a recording that runs, or a failure that
 * says there is none.
 *
 * It works in the application scope, as Stop does. A hiker who goes straight Back closes the screen
 * that asked, and a start cut off halfway would leave them walking on unrecorded, with an open,
 * empty session in the journal for the next start to go on with. Whoever asked waits for it, and
 * cancels only its own wait.
 */
internal class RecordingStarts(
    private val runtime: RecordingSessionRuntime,
    private val engineMutex: Mutex,
    private val scope: CoroutineScope,
    /** Takes back the recording this start opened, which shows already and never ran, journal included. */
    private val takeBack: suspend () -> Unit
) {
    private val pending = AtomicInteger()

    /** See [DefaultRecordingController.isStartPending]. */
    val isPending: Boolean
        get() = pending.get() > 0

    suspend fun carryThrough(start: suspend () -> Unit) {
        pending.incrementAndGet()
        val carried = scope.async { engineMutex.withLock { startOrFail(start) } }
        // However it ends, and even when the scope ended before it could begin: a start left pending
        // would keep every trail from being followed. Its recording or failure is published by then.
        carried.invokeOnCompletion { pending.decrementAndGet() }
        carried.await()
    }

    /** What the engine does not know how to fail on still reaches a caller that waits, but it may be alone. */
    @Suppress("TooGenericExceptionCaught") // Whatever it is, a hiker who went Back must hear of it.
    private suspend fun startOrFail(start: suspend () -> Unit) {
        runtime.sessionOpenedByStart = null
        try {
            start()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unforeseen: Exception) {
            val current = runtime.stateFlow.value
            when {
                current.sessionId == null ->
                    runtime.fail(RecordingFailure.StartRefused, endLocationUpdates = false)
                // A session shows a moment before Android is asked for fixes: it only looks recorded.
                current.isCapturingFixes && !current.isLocationConfirmed ->
                    if (current.sessionId == runtime.sessionOpenedByStart) {
                        takeBack()
                    } else {
                        // An older one, as recovery brings back, holds a hike: it fails, and all of it is kept.
                        runtime.fail(RecordingFailure.LocationUnavailable)
                    }
            }
            throw unforeseen
        }
    }
}

/**
 * [work]'s own answer, or a failure for whatever it threw instead of one: the journal a start has just
 * opened must not stay behind for the next, whatever kept the draft from being claimed.
 */
@Suppress("TooGenericExceptionCaught")
internal suspend fun <T> unforeseenAsFailure(work: suspend () -> Result<T>): Result<T> = try {
    work()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (unforeseen: Exception) {
    Result.failure(unforeseen)
}
