package app.openhikes.wear.complication

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * An alarm that rings in this process alone and does not wake the watch: late while it sleeps, then
 * as soon as it is awake. A coroutine's `delay` stands still while the watch sleeps, so on a hiker's
 * rest it would let a hike under way run out on the watch face.
 */
class AlarmElapsedTimer @Inject constructor(@ApplicationContext private val context: Context) : ElapsedTimer {
    override suspend fun wait(millis: Long): Unit = suspendCancellableCoroutine { waiting ->
        val alarms = context.getSystemService(AlarmManager::class.java)
        val listener = AlarmManager.OnAlarmListener { if (waiting.isActive) waiting.resume(Unit) }
        // On the main looper, its default.
        alarms.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + millis, TAG, listener, null)
        waiting.invokeOnCancellation { alarms.cancel(listener) }
    }

    private companion object {
        const val TAG = "openhikes:complication"
    }
}
