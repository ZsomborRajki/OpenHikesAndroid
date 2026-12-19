package app.openhikes.core.network

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Executes an OkHttp [Call] and runs [block] over its [Response] while tied to the current
 * coroutine's cancellation. Cancelling the coroutine invokes [Call.cancel] immediately so a blocked
 * handshake, header wait, or body read unblocks instead of waiting for the socket timeout, and
 * surfaces cancellation rather than the resulting [IOException].
 */
internal suspend fun <T> OkHttpClient.executeCancellably(request: Request, block: suspend (Response) -> T): T =
    newCall(request).executeCancellably(block)

internal suspend fun <T> Call.executeCancellably(block: suspend (Response) -> T): T = coroutineScope {
    ensureActive()
    val finished = AtomicBoolean(false)
    val cancelWatch = launch(start = CoroutineStart.UNDISPATCHED) {
        suspendCancellableCoroutine<Nothing> { continuation ->
            continuation.invokeOnCancellation {
                if (!finished.get()) cancel()
            }
        }
    }
    try {
        execute().use { response -> block(response) }
    } catch (failure: IOException) {
        ensureActive()
        throw failure
    } finally {
        finished.set(true)
        cancelWatch.cancel()
    }
}
