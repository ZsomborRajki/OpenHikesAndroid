package app.openhikes.core.testing.android.recomposition

import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.RecomposerInfo
import androidx.compose.runtime.tooling.CompositionObserverHandle
import androidx.compose.runtime.tooling.CompositionRegistrationObserver
import androidx.compose.runtime.tooling.ObservableComposition
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Puts a [CompositionWatch] on every composition of every recomposer that runs, including the
 * subcompositions of lazy lists, `BoxWithConstraints`, dialogs and popups, and passes what they
 * see to every sink. A composition takes one observer, so like the tracer this is shared.
 *
 * It has to be there before a composition's first pass. A recomposer reports a composition as it
 * starts to build it and lists it only once it is built, so an observer that arrives during the
 * first pass is never told of the composition under way: the whole root composition would go
 * unwatched, and with it whether a scope seen later is new. A Compose test rule starts its
 * recomposer before the test body, so the first sink starts a collector of the running
 * recomposers that observes each the moment it starts, on the thread that started it. The
 * collector's scope is this object's own: started with the first sink, cancelled with the last.
 */
@OptIn(ExperimentalComposeRuntimeApi::class)
internal object CompositionWatches : CompositionRegistrationObserver, ScopeSink {
    /** Runs a continuation where it is resumed, so the collector is inside the recomposer's own start. */
    private object Inline : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }

    private val sinks = CopyOnWriteArrayList<ScopeSink>()
    private var listed: Set<RecomposerInfo> = emptySet()
    private val watched = IdentityHashMap<RecomposerInfo, CompositionObserverHandle>()
    private var following: CoroutineScope? = null

    @Synchronized
    fun add(sink: ScopeSink) {
        sinks.addIfAbsent(sink)
        if (following != null) return
        following = CoroutineScope(SupervisorJob() + Inline).also { scope ->
            scope.launch { Recomposer.runningRecomposers.collect(::attach) }
        }
    }

    @Synchronized
    fun remove(sink: ScopeSink) {
        sinks.remove(sink)
        if (sinks.isNotEmpty()) return
        following?.cancel()
        following = null
        watched.values.forEach { it.dispose() }
        watched.clear()
        listed = emptySet()
    }

    /**
     * A second chance at the start of each composition pass, for a recomposer the collector was
     * not told of in time. Cheap when nothing changed: the running set is the same object until a
     * recomposer comes or goes.
     */
    fun attachToRunningRecomposers() = attach(Recomposer.runningRecomposers.value)

    @Synchronized
    private fun attach(running: Set<RecomposerInfo>) {
        if (running === listed || sinks.isEmpty()) return
        listed = running
        watched.keys.retainAll { known -> running.any { it === known } }
        for (recomposer in running) {
            if (recomposer !in watched) watched[recomposer] = recomposer.observe(this)
        }
    }

    override fun onCompositionRegistered(composition: ObservableComposition) {
        composition.setObserver(CompositionWatch(this))
    }

    override fun onCompositionUnregistered(composition: ObservableComposition) = Unit

    override fun scopeEntered(scope: Any, cause: String?) {
        for (sink in sinks) sink.scopeEntered(scope, cause)
    }

    override fun scopeExited(scope: Any) {
        for (sink in sinks) sink.scopeExited(scope)
    }

    override fun scopeDisposed(scope: Any) {
        for (sink in sinks) sink.scopeDisposed(scope)
    }
}
