package app.openhikes.core.data

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

/**
 * Settles, for an import someone may stop, whether its file is in the library: the import asks
 * [tryBeginCommit] just before it writes its hikes, and the one stopping it asks [close]. Exactly
 * one of them wins. Put it in the context of the coroutine that runs
 * [HikeRepository.importGpxUri] or [HikeRepository.importIncomingGpxUri].
 *
 * Without it, a Stop that lands while the write is under way would cancel a caller whose hikes are
 * already kept (the write itself runs non-cancellable), and the caller would count a file that is
 * in the library as left out. With it, a stop before the write keeps nothing, and a stop after the
 * write has begun waits for it, which takes no longer than the database write.
 */
class GpxImportCommitGate : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<GpxImportCommitGate>

    private val state = AtomicInteger(OPEN)

    /** Whether the import may write its hikes: `false` once [close] won, and it keeps nothing. */
    fun tryBeginCommit(): Boolean = state.compareAndSet(OPEN, COMMITTING) || state.get() == COMMITTING

    /**
     * Stops the import before it writes: `true` if it has not begun to and now never will, `false`
     * if its write has begun, so its result must be waited for rather than dropped.
     */
    fun close(): Boolean = state.compareAndSet(OPEN, CLOSED) || state.get() == CLOSED
}

private const val OPEN = 0
private const val COMMITTING = 1
private const val CLOSED = 2

/** Whether the import running in this coroutine may write its hikes; see [GpxImportCommitGate]. */
suspend fun mayCommitGpxImport(): Boolean = currentCoroutineContext()[GpxImportCommitGate]?.tryBeginCommit() != false
