package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/**
 * Tells an engine when to say that its outing waits because Location is off on the phone, and when
 * Location is back.
 *
 * Going off is told only once it has lasted [SETTLES_AFTER_MILLIS], so a switch turned off and on
 * again posts nothing, and [FLAPPING_SETTLES_AFTER_MILLIS] when Location had only just come back, so
 * one that keeps going off and on does not post, pause and resume over and over. It is told with
 * the time Location really went. Coming back is told at once. All three times are counted by the
 * time that passes, never by the phone's clock, which can be changed meanwhile.
 *
 * What is told here is only the wait and its words. The break in the route does not hang on it: it
 * belongs to every stretch Location was off for, one of a second too, and is on the fixes themselves
 * ([app.openhikes.core.model.LocationFix.locationOffAtElapsedMillis]). iOS draws no line between
 * short and long either: a recording there ends its line the moment Location goes. A leg that is
 * merely long for want of a signal stays a leg, which *Check Route* offers to look at; across this
 * one the phone was told not to look. A flicker so costs the few meters between two fixes, never a
 * straight line over ground nobody saw.
 *
 * A [delay] stands still while the phone sleeps. An outage slept through is not told, as there is
 * nothing left to wait for, and its break is on the first fix after it all the same.
 */
internal class LocationOffWatch(
    private val locationFeed: LocationFeed,
    private val clock: HikeClock,
    private val onWentOff: suspend (sinceEpochMillis: Long) -> Unit,
    private val onCameBack: suspend () -> Unit
) {
    private class Outage(val sinceEpochMillis: Long, val sinceElapsedMillis: Long, val settlesAfterMillis: Long)

    private var outage: Outage? = null
    private var lastBackElapsedMillis: Long? = null

    /**
     * Collects when Location went off beside whether it is: a switch that was off and on again
     * before this looked is seen by the first alone, and an engine may have begun to wait meanwhile.
     */
    suspend fun run() {
        combine(locationFeed.isLocationOff, locationFeed.locationOffAtElapsedMillis, ::Pair)
            .distinctUntilChanged()
            .collectLatest { (isOff, _) ->
                if (isOff) {
                    val current = outage ?: beginOutage()
                    val lasted = clock.monotonicMillis() - current.sinceElapsedMillis
                    delay(current.settlesAfterMillis - lasted)
                    // Told to the end, whatever the switch does meanwhile: the engine writes as it goes.
                    withContext(NonCancellable) { onWentOff(current.sinceEpochMillis) }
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

    private suspend fun endOutage() {
        if (outage != null) lastBackElapsedMillis = clock.monotonicMillis()
        outage = null
        onCameBack()
    }

    companion object {
        const val SETTLES_AFTER_MILLIS = 3_000L
        const val FLAPPING_SETTLES_AFTER_MILLIS = 30_000L
        const val FLAPPING_WINDOW_MILLIS = 60_000L
    }
}
