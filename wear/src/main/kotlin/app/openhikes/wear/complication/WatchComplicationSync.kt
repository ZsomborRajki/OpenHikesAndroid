package app.openhikes.wear.complication

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.WatchGlanceAsk
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** Asks the system to fetch the watch face complication again. It does nothing when no face shows it. */
fun interface ComplicationRefresher {
    fun requestUpdate()
}

/**
 * Waits by the time that passes on the watch, the time it sleeps included. Late if it has to be, never
 * early.
 */
fun interface ElapsedTimer {
    suspend fun wait(millis: Long)
}

/**
 * Keeps the watch face complication in step with [WatchGlances], when [WatchGlanceAsk] says that a
 * request is worth it.
 *
 * The first request of a process goes out as soon as its journal is read. The app's process starts
 * after a restart of the watch and after an update of the app
 * ([app.openhikes.wear.surfaces.InterruptedHikeCheckReceiver]) and with every message of the phone's,
 * so a face still showing what an earlier process said is put right then.
 */
@Singleton
class WatchComplicationSync @Inject constructor(
    private val glances: WatchGlances,
    private val refresher: ComplicationRefresher,
    private val timer: ElapsedTimer,
    private val clock: HikeClock,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val rings = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // Touched only by the one collector [start] launches.
    private var lastAsk: WatchGlanceAsk? = null
    private var ring: Job? = null
    private var ringsAtMillis: Long? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch { merge(glances.changes, rings).conflate().collect { look() } }
    }

    private fun look() {
        val glance = glances.current() ?: return
        val now = clock.monotonicMillis()
        val wallAhead = clock.wallEpochMillis() - now
        val last = lastAsk
        val due = if (last == null) 0L else last.millisUntilNext(glance, now, wallAhead)
        if (due != 0L) {
            ringIn(due, now)
            return
        }
        val ask = last?.followedBy(glance, now, wallAhead) ?: WatchGlanceAsk(glance, now, wallAhead)
        lastAsk = ask
        refresher.requestUpdate()
        ringIn(ask.millisUntilNext(glance, now, wallAhead), now)
    }

    /** Looks again in [millis], in place of any look set before. One already set for then stands. */
    private fun ringIn(millis: Long?, nowMillis: Long) {
        val at = millis?.let { nowMillis + it }
        if (at == ringsAtMillis) return
        ring?.cancel()
        ringsAtMillis = at
        ring = millis?.let {
            scope.launch {
                timer.wait(it)
                rings.emit(Unit)
            }
        }
    }
}
