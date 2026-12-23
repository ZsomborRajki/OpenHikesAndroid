package app.openhikes.core.data

import app.openhikes.core.model.TrailGraph
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/**
 * Runs everything on [delegate] and knows while it does: work that never suspends cannot ask its
 * coroutine where it is running, so a test asks the dispatcher instead.
 */
internal class WatchedDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
    var isRunning = false
        private set

    override fun dispatch(context: CoroutineContext, block: Runnable) = delegate.dispatch(context) {
        isRunning = true
        try {
            block.run()
        } finally {
            isRunning = false
        }
    }
}

/** This graph, calling [onRead] for each of its nodes and edges as it is read. */
internal fun TrailGraph.watched(onRead: () -> Unit): TrailGraph =
    TrailGraph(nodes = WatchedList(nodes, onRead), edges = WatchedList(edges, onRead))

private class WatchedList<T>(private val items: List<T>, private val onRead: () -> Unit) : AbstractList<T>() {
    override val size: Int
        get() = items.size

    override fun get(index: Int): T {
        onRead()
        return items[index]
    }
}
