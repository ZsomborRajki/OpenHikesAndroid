package app.openhikes.core.data

import android.os.CancellationSignal
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One blocking call into another app's document provider, which whoever asked for it may give up
 * on. Cancelling a coroutine does not end a thread blocked in such a call, so [abandon] ends what
 * can be ended:
 *
 * - The provider is asked, through [signal], to stop a query or an open still under way, so one
 *   that downloads the file before it answers can drop the download.
 * - The stream it handed over is closed, which wakes a thread blocked reading a pipe or a socket.
 * - A stream it hands over later is closed unread.
 *
 * A provider that ignores the signal keeps its one background thread until it answers or its
 * process ends: Android offers no way out of a binder call. Nobody waits for that thread, and what
 * it comes back with is dropped.
 *
 * [caller] is cancelled at the moment the call is given up on, and [abandon] runs a little later.
 */
internal class DocumentCall(private val caller: Job) {
    val signal = CancellationSignal()
    private val stream = AtomicReference<InputStream?>()

    /** Hands [opened] to [consume] and closes it after, or unread if the call was given up on. */
    fun <T> reading(opened: InputStream, consume: (InputStream) -> T): T = opened.use { input ->
        // In this order: a call given up on after the check finds the stream here to close.
        stream.set(input)
        caller.ensureActive()
        consume(input)
    }

    fun abandon() {
        signal.cancel()
        try {
            stream.get()?.close()
        } catch (_: IOException) {
            // Nothing is read from it any more.
        }
    }
}

/**
 * Runs the blocking [call] on [calls], and abandons it ([DocumentCall]) as soon as the caller is
 * cancelled. That happens on [cleanup], never on the thread that cancelled, because closing a
 * provider's file can itself wait for the provider, nor on [calls], whose every thread may be
 * waiting to be let go.
 */
internal suspend fun <T> documentCall(
    calls: CoroutineDispatcher,
    cleanup: CoroutineDispatcher,
    call: (DocumentCall) -> T
): T = withContext(calls) {
    val underWay = DocumentCall(coroutineContext.job)
    val giveUp = launch(cleanup, CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            underWay.abandon()
        }
    }
    val answer = runCatching { call(underWay) }
    // How a call given up on ended, with an error or half an answer, is nobody's business.
    ensureActive()
    giveUp.cancel()
    answer.getOrThrow()
}
