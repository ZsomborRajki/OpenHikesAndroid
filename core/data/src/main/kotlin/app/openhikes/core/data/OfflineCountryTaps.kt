package app.openhikes.core.data

import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineDownloadPhase
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async

/**
 * Carries out what the hiker taps on their offline maps, in the order of the taps, so the last one wins.
 *
 * Each tap draws a number as it is made, and a download carries the number of the tap that asked for
 * it as its attempt. [carryOut] begins on the caller's thread, so a tap also takes its place in the
 * repository's queue, which is fair, before the next tap can be made. Try Again alone does not wait
 * for its turn, because its row shows it at once: by the numbers, a removal tapped before it still
 * knows to leave it alone ([isRetriedAfter]).
 *
 * Files the server's list newly names come down without a tap. They come only from a list asked for
 * after the area's last Cancel or Delete ([isStoppedAfter]), never from one that was already being read.
 */
internal class OfflineCountryTaps(private val scope: CoroutineScope) {
    private val last = AtomicLong()
    private val stops = ConcurrentHashMap<String, Long>()

    /** The next number, for a tap or for anything else that has to be placed among the taps. */
    fun next(): Long = last.incrementAndGet()

    /** The number of a tap that stops whatever comes down for [countryId]. */
    fun nextStop(countryId: String): Long = next().also { stops[countryId] = it }

    fun isStoppedAfter(number: Long, countryId: String): Boolean = (stops[countryId] ?: 0L) > number

    /**
     * Runs [action] in the application's scope, so it is carried out even when the hiker leaves the
     * screen at once. The caller waits for it, and a caller that is canceled only stops waiting.
     */
    suspend fun <T> carryOut(action: suspend () -> T): T =
        scope.async(start = CoroutineStart.UNDISPATCHED) { action() }.await()
}

/** Whether [countryId] shows a Try Again tapped after [number]. */
internal fun OfflineCountriesState.isRetriedAfter(number: Long, countryId: String): Boolean =
    downloads[countryId]?.let { it.phase == OfflineDownloadPhase.STARTING && it.attemptId > number } == true
