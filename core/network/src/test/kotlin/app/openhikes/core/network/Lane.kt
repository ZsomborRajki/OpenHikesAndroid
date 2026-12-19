package app.openhikes.core.network

import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher

/**
 * A dispatcher that runs nothing until the test runs it, on the test's own thread, so the test
 * decides how readers and a shared fetch interleave instead of leaving it to thread timing.
 */
internal class Lane : CoroutineDispatcher() {
    private val queue = ConcurrentLinkedQueue<Runnable>()

    val isIdle: Boolean get() = queue.isEmpty()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.add(block)
    }

    /** Runs what is queued here, and whatever that queues here, until nothing is. */
    fun run() {
        while (true) {
            val next = queue.poll() ?: return
            next.run()
        }
    }
}

/** Runs [lanes] in turn until none has anything left to run. */
internal fun settle(vararg lanes: Lane) {
    while (lanes.any { !it.isIdle }) lanes.forEach(Lane::run)
}
