package app.openhikes.core.location

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingStartTownSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Asks once per recording what town it started in, and holds the answer for the name the walk is
 * offered at Stop.
 *
 * ## Asked at the start, never waited for
 *
 * The question is put with the walk's first point: a recording's first accepted fix, the first
 * carried point of a walk a recording took over (where the hike began, not where recording took
 * it on), or the first point of a recovered journal. A trailhead often has no signal, so nothing
 * waits for the answer: Stop, the stop sheet, the Quick Settings tile and the watch all read what
 * has arrived, and a walk whose town is still on its way is named without it.
 *
 * ## Held, not written
 *
 * The answer lives only here until a save reads it. The draft's name, which the ongoing
 * notification shows on the lock screen, keeps its time of day, as on iOS: the town is not shown
 * where anyone holding the phone can read it, and the hiker sees it first in the stop sheet. A
 * relaunch that recovers the walk asks again about the same first point.
 *
 * ## The answer belongs to the recording that asked
 *
 * An answer that lands after that recording was saved or discarded, or after another started, is
 * dropped rather than naming a walk somewhere else.
 */
internal class RecordingStartTownNamer(
    private val source: RecordingStartTownSource,
    private val scope: CoroutineScope
) {
    private val lock = Any()
    private var askedSessionId: String? = null
    private var answeredSessionId: String? = null
    private var answer: String? = null
    private var lookup: Job? = null

    /** Asks about [start] if nothing has been asked yet for [sessionId]; later calls ask nothing. */
    fun nameStart(sessionId: String, start: GeoCoordinate) {
        synchronized(lock) {
            if (askedSessionId == sessionId) return
            lookup?.cancel()
            askedSessionId = sessionId
            answeredSessionId = null
            answer = null
            lookup = scope.launch {
                val town = runCatching { source.townName(start) }.getOrNull()
                ensureActive()
                synchronized(lock) {
                    if (askedSessionId == sessionId) {
                        answeredSessionId = sessionId
                        answer = town
                    }
                }
            }
        }
    }

    /** The town [sessionId] started in, once its answer is back; `null` before then or for another. */
    fun town(sessionId: String?): String? = synchronized(lock) {
        answer.takeIf { sessionId != null && answeredSessionId == sessionId }
    }

    /** Drops the answer and any question still out, when a recording ends or is discarded. */
    fun forget() {
        synchronized(lock) {
            lookup?.cancel()
            lookup = null
            askedSessionId = null
            answeredSessionId = null
            answer = null
        }
    }
}
