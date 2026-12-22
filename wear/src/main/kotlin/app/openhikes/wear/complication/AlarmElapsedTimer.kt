package app.openhikes.wear.complication

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * An alarm that rings in this process alone and wakes the watch. A coroutine's `delay` stands still
 * while the watch sleeps, so on a hiker's rest it would let a hike under way run out on the watch face.
 * So could an alarm that does not wake it: Android holds those back for up to an hour once the screen
 * has been off for half of one.
 *
 * Android may ring it late by three quarters of the wait, and in Doze, which a watch lying still goes
 * into, not before Doze ends. The face then shows the way into the app too early, until the watch is
 * picked up: the alarm rings then, and the hike is back.
 */
class AlarmElapsedTimer @Inject constructor(@ApplicationContext private val context: Context) : ElapsedTimer {
    override suspend fun wait(millis: Long): Unit = suspendCancellableCoroutine { waiting ->
        val alarms = context.getSystemService(AlarmManager::class.java)
        val listener = AlarmManager.OnAlarmListener { if (waiting.isActive) waiting.resume(Unit) }
        // On the main looper, its default.
        alarms.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + millis, TAG, listener, null)
        waiting.invokeOnCancellation { alarms.cancel(listener) }
    }

    private companion object {
        const val TAG = "openhikes:complication"
    }
}
