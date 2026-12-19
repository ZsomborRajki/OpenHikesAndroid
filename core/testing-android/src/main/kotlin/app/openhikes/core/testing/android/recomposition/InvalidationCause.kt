package app.openhikes.core.testing.android.recomposition

import androidx.compose.runtime.State
import androidx.compose.runtime.snapshots.Snapshot
import app.openhikes.core.testing.recomposition.RecompositionTrace

/**
 * Names what invalidated a scope by the type of value it holds, which is as much as Compose
 * knows: a state object has no name. `State<RecordingUiState>` is a `collectAsStateWithLifecycle`
 * of that flow; `State<Float>` is usually an animation read during composition.
 *
 * `invalidate()` is a scope invalidated by hand rather than by state. Nearly always that is a
 * content lambda whose parent ran again and built it anew with different captures, which
 * invalidates every scope that called the old one.
 */
internal fun describeInvalidation(value: Any?): String = when (value) {
    null -> RecompositionTrace.INVALIDATED_BY_HAND
    is State<*> -> {
        val held = runCatching { Snapshot.withoutReadObservation { value.value } }.getOrNull()
        // The runtime's type for a derived state is not public, so it is known by its class name.
        val holder = if ("Derived" in value.javaClass.simpleName) "derivedStateOf" else "State"
        "$holder<${heldTypeName(held)}>"
    }
    else -> value.javaClass.simpleName
}

/**
 * The same name on every run: a list by its interface rather than whichever implementation its
 * size picked, and a lambda without the address the JVM puts in its class name.
 */
private fun heldTypeName(value: Any?): String = when (value) {
    null -> "null"
    is List<*> -> "List"
    is Set<*> -> "Set"
    is Map<*, *> -> "Map"
    is Function<*> -> "lambda"
    is Int -> "Int"
    is Char -> "Char"
    else -> value.javaClass.name.substringAfterLast('.').replace('$', '.')
}
