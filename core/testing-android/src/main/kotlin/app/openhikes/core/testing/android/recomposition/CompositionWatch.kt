package app.openhikes.core.testing.android.recomposition

import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import java.util.IdentityHashMap

/** Told when the runtime enters and leaves a restart scope, on the thread composing it. */
internal interface ScopeSink {
    /** @param cause what invalidated the scope since it last ran, or null if nothing did. */
    fun scopeEntered(scope: Any, cause: String?)

    fun scopeExited(scope: Any)

    fun scopeDisposed(scope: Any)
}

/**
 * Follows one composition: which state invalidated each of its scopes, and when each scope is
 * entered and left.
 *
 * An invalidation is the reason for the next run of its scope, so it waits here until that scope
 * is entered. One that the pass never acts on (a `derivedStateOf` whose result did not change) is
 * dropped when the pass ends, or it would be blamed for a later run it had nothing to do with. One
 * that arrives during a pass may be for the next, so it is kept one pass longer.
 */
@OptIn(ExperimentalComposeRuntimeApi::class)
internal class CompositionWatch(private val sink: ScopeSink) : CompositionObserver {
    private var waiting = IdentityHashMap<RecomposeScope, MutableSet<String>>()
    private var arrivedWhileComposing = IdentityHashMap<RecomposeScope, MutableSet<String>>()
    private var composing = false

    override fun onBeginComposition(composition: ObservableComposition) = synchronized(this) { composing = true }

    override fun onEndComposition(composition: ObservableComposition) = synchronized(this) {
        composing = false
        waiting = arrivedWhileComposing
        arrivedWhileComposing = IdentityHashMap()
    }

    override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) {
        val cause = describeInvalidation(value)
        synchronized(this) {
            (if (composing) arrivedWhileComposing else waiting).getOrPut(scope, ::sortedSetOf) += cause
        }
    }

    override fun onScopeEnter(scope: RecomposeScope) {
        val causes = synchronized(this) {
            val before = waiting.remove(scope).orEmpty()
            val during = arrivedWhileComposing.remove(scope).orEmpty()
            (before + during).takeIf { it.isNotEmpty() }
        }
        sink.scopeEntered(scope, causes?.sorted()?.joinToString(", "))
    }

    override fun onScopeExit(scope: RecomposeScope) = sink.scopeExited(scope)

    override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit

    override fun onScopeDisposed(scope: RecomposeScope) {
        synchronized(this) {
            waiting.remove(scope)
            arrivedWhileComposing.remove(scope)
        }
        sink.scopeDisposed(scope)
    }
}
