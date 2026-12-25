package app.openhikes.core.location

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/** Puts off what is dispatched while [isHolding], as a busy phone may, until [release]. */
internal class HoldingDispatcher(private val dispatcher: CoroutineDispatcher) : CoroutineDispatcher() {
    var isHolding = false
    private val held = ArrayList<Pair<CoroutineContext, Runnable>>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (isHolding) held += context to block else dispatcher.dispatch(context, block)
    }

    fun runNext() {
        val (context, block) = held.removeAt(0)
        dispatcher.dispatch(context, block)
    }

    fun release() {
        isHolding = false
        held.forEach { (context, block) -> dispatcher.dispatch(context, block) }
        held.clear()
    }
}
