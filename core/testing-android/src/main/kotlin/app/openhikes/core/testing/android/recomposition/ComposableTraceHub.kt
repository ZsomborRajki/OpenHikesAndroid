package app.openhikes.core.testing.android.recomposition

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The one `CompositionTracer` a process can have, shared by everything in a test JVM that wants
 * to know which composables run.
 *
 * The Compose compiler puts a marker at the start and end of every composable function's body,
 * naming the function and its file and line, and the runtime hands them to a single tracer. A body
 * that is skipped reaches neither marker, so a marker is a composable that really ran. A test that
 * set its own tracer would silence the recomposition trace for the rest of that test, which is why
 * both go through here.
 */
@OptIn(InternalComposeTracingApi::class)
internal object ComposableTraceHub : CompositionTracer {
    /** Told of every composable body that starts and ends, on the thread composing it. */
    interface Listener {
        /** [dirty1] and [dirty2] are the compiler's change bits for this call. */
        fun composableStarted(name: String, dirty1: Int, dirty2: Int)

        fun composableEnded()
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    fun add(listener: Listener) {
        listeners.addIfAbsent(listener)
        Composer.setTracer(this)
    }

    fun remove(listener: Listener) {
        listeners.remove(listener)
        if (listeners.isEmpty()) Composer.setTracer(null)
    }

    override fun isTraceInProgress(): Boolean = true

    override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
        for (listener in listeners) listener.composableStarted(info, dirty1, dirty2)
    }

    override fun traceEventEnd() {
        for (listener in listeners) listener.composableEnded()
    }
}
