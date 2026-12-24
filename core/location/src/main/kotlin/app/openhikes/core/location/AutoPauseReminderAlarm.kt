package app.openhikes.core.location

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** One Auto-Pause of the recording [sessionId], since the hiker stopped at [stoppedAtEpochMillis] of the hike clock. */
data class RecordingAutoPause(val sessionId: String, val stoppedAtEpochMillis: Long)

/**
 * Wakes the phone when the reminder of a long Auto-Pause is due
 * ([app.openhikes.core.model.HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS]).
 *
 * It is for the hiker who went into a hut and forgot the recording. Their phone lies still and sleeps,
 * and Android may end the app: a coroutine's delay counts only the time the phone is awake, and is gone
 * with the process. Android keeps an alarm, wakes the phone for it, and starts a process if there is
 * none ([AutoPauseReminderReceiver]). It counts elapsed realtime, which no change of the clock or the
 * time zone moves.
 *
 * ## How late it may ring
 *
 * Never early. By Android's documentation an inexact alarm rings within an hour of its time, except
 * while the phone saves battery. For a sleeping phone (Doze) it names no limit, only that an alarm set
 * this way rings there too, though no more than one of an app's in nine to fifteen minutes. OpenHikes
 * has no other to use that up: an [ArrivalGiveUpAlarm] waits only while nothing is recorded.
 * Measured on Android 16 in Doze, it rang at the end of a window three quarters as long as the wait. An
 * Auto-Pause begins five minutes after the hiker stopped, so for the 25 left that is up to 19 more.
 *
 * That is good enough here, so no exact-alarm permission is asked for. Nothing hangs on the minute:
 * who forgot the recording for half an hour has still forgotten it later, and the reminder says how
 * long it has been by then.
 *
 * ## After a restart of the phone
 *
 * Android forgets every alarm then, and this one is not set again: once the phone is up,
 * [InterruptedHikeCheckReceiver] tells the hiker that the recording stopped.
 */
interface AutoPauseReminderAlarm {
    /** Wakes the phone for [pause] once its elapsed realtime is [atElapsedMillis], replacing any earlier wake-up. */
    fun schedule(pause: RecordingAutoPause, atElapsedMillis: Long)

    /** Forgets the wake-up, an ended process's too; safe when none was set. */
    fun cancel()

    /** No wake-up: for components and tests that wait for no reminder. */
    object None : AutoPauseReminderAlarm {
        override fun schedule(pause: RecordingAutoPause, atElapsedMillis: Long) = Unit

        override fun cancel() = Unit
    }
}

/** [AutoPauseReminderAlarm] on the platform [AlarmManager], delivered to [AutoPauseReminderReceiver]. */
@Singleton
internal class AndroidAutoPauseReminderAlarm @Inject constructor(@ApplicationContext private val context: Context) :
    AutoPauseReminderAlarm {
    private val alarmManager: AlarmManager? = context.getSystemService(AlarmManager::class.java)

    override fun schedule(pause: RecordingAutoPause, atElapsedMillis: Long) {
        val wakeUp = wakeUpIntent(AutoPauseReminderReceiver.intentFor(context, pause))
        alarmManager?.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMillis, wakeUp)
    }

    override fun cancel() {
        alarmManager?.cancel(wakeUpIntent(AutoPauseReminderReceiver.intentFor(context, pause = null)))
    }

    /**
     * Explicit and immutable: only [AutoPauseReminderReceiver] receives it, and nothing can change it.
     * Which pause it names makes no other alarm of it, so there is only ever one.
     */
    private fun wakeUpIntent(intent: Intent): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private companion object {
        const val REQUEST_CODE = 5103
    }
}
