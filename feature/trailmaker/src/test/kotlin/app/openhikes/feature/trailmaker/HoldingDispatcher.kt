package app.openhikes.feature.trailmaker

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/**
 * Hands everything to [delegate], except the next block after [holdsNext] is set: that one waits in
 * [held] until a test runs it, so work still under way ends when the test says so.
 */
internal class HoldingDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    var holdsNext = false
    var held: Runnable? = null
        private set

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (holdsNext) {
            holdsNext = false
            held = block
        } else {
            delegate.dispatch(context, block)
        }
    }
}
