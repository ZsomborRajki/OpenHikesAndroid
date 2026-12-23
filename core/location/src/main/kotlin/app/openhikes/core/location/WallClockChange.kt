package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.LiveUpdateArbiter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What Android's word that the wall clock was changed does for an outing under way: its
 * notification's stopwatch and its widgets' snapshot are put on the new clock at once, without a
 * fix, which a hiker at rest or a paused recording does not get. Each is posted or written at most
 * once for one change, whether this or the next fix comes first.
 *
 * Android's 12/24-hour switch sends the same word with no change in the time, and a new time zone
 * changes only how it reads: then the widgets are only drawn again.
 */
@Singleton
class WallClockChange @Inject constructor(
    private val notificationController: LiveUpdateNotificationController,
    private val recordingWidgetSync: RecordingWidgetSync,
    private val trailWalkWidgetSync: TrailWalkWidgetSync,
    private val updateDispatcher: WidgetUpdateDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    fun onTimeChanged() {
        applicationScope.launch {
            notificationController.onWallClockChanged()
            // Written first, and drawn by the write, so no widget is drawn from the old clock.
            val recordingDrawn = recordingWidgetSync.onWallClockChanged()
            val walkDrawn = trailWalkWidgetSync.onWallClockChanged()
            if (!recordingDrawn && !walkDrawn) updateDispatcher.requestTrailWidgetUpdate()
        }
    }
}

/** What the wall clock read, or would have, at elapsed realtime zero: it moves only when that clock is changed. */
internal fun OpenHikesClock.wallClockAtBootMillis(): Long = nowEpochMillis() - monotonicMillis()

/**
 * How far the wall clock was changed since it had [atBootMillis] as its [wallClockAtBootMillis], or
 * zero for no more than reading the two clocks can account for.
 */
internal fun OpenHikesClock.wallClockShiftSince(atBootMillis: Long): Long =
    (wallClockAtBootMillis() - atBootMillis).takeIf { abs(it) >= LiveUpdateArbiter.MINIMUM_TIMER_SHIFT_MILLIS } ?: 0L
