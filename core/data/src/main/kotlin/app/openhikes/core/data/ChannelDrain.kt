package app.openhikes.core.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel

/** Hands each element to [save], one at a time, and carries on after one that could not be written. */
internal suspend fun <T> ReceiveChannel<T>.drainInto(save: suspend (T) -> Unit) {
    for (next in this) {
        try {
            save(next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) {
            // A transient storage failure costs this write, not the ones after it.
        }
    }
}
