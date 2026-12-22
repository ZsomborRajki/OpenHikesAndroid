package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/**
 * Tells an engine when Location went off on the phone under its outing, and when it is back.
 *
 * Going off is told only once it has lasted [SETTLES_AFTER_MILLIS], so a switch turned off and on
 * again is nothing, and [FLAPPING_SETTLES_AFTER_MILLIS] when Location had only just come back, so
 * one that keeps going off and on does not post, pause and resume over and over. It is told with
 * the time Location really went. Coming back is told at once.
 *
 * A [delay] stands still while the phone sleeps. An outage slept through is measured by elapsed
 * realtime when Location is back, and told then, so its gap is marked all the same.
 */
internal class LocationOffWatch(
    private val locationFeed: LocationFeed,
    private val clock: HikeClock,
    private val onWentOff: suspend (sinceEpochMillis: Long) -> Unit,
    private val onCameBack: suspend () -> Unit
) {
    private class Outage(val sinceEpochMillis: Long, val sinceElapsedMillis: Long, val settlesAfterMillis: Long) {
        var isTold: Boolean = false
    }

    private var outage: Outage? = null
    private var lastBackElapsedMillis: Long? = null

    suspend fun run() {
        locationFeed.isLocationOff.collectLatest { isOff ->
            if (isOff) {
                val began = beginOutage()
                delay(began.settlesAfterMillis)
                // Told to the end, whatever the switch does meanwhile: the engine writes as it goes.
                withContext(NonCancellable) { tell(began) }
            } else {
                withContext(NonCancellable) { endOutage() }
            }
        }
    }

    private fun beginOutage(): Outage {
        val now = clock.monotonicMillis()
        val hasJustComeBack = lastBackElapsedMillis?.let { now - it < FLAPPING_WINDOW_MILLIS } == true
        return Outage(
            sinceEpochMillis = clock.nowEpochMillis(),
            sinceElapsedMillis = now,
            settlesAfterMillis = if (hasJustComeBack) FLAPPING_SETTLES_AFTER_MILLIS else SETTLES_AFTER_MILLIS
        ).also { outage = it }
    }

    private suspend fun tell(current: Outage) {
        current.isTold = true
        onWentOff(current.sinceEpochMillis)
    }

    private suspend fun endOutage() {
        val now = clock.monotonicMillis()
        outage?.let { ended ->
            if (!ended.isTold && now - ended.sinceElapsedMillis >= ended.settlesAfterMillis) tell(ended)
            lastBackElapsedMillis = now
        }
        outage = null
        onCameBack()
    }

    companion object {
        const val SETTLES_AFTER_MILLIS = 3_000L
        const val FLAPPING_SETTLES_AFTER_MILLIS = 30_000L
        const val FLAPPING_WINDOW_MILLIS = 60_000L
    }
}
