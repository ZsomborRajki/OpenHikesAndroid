package app.openhikes.core.location

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wakes the phone when the reminder of a long Auto-Pause is due
 * ([app.openhikes.core.model.HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS]).
 *
 * It is for the hiker who went into a hut and forgot the recording. Their phone lies still and sleeps,
 * and a coroutine's delay counts only the time it is awake. Android keeps an alarm and wakes the phone
 * for it. It counts elapsed realtime, which no change of the clock or the time zone moves.
 *
 * The alarm outlives the process that set it, and the pause does not: a recording whose process ended
 * has stopped. [AutoPauseReminderReceiver] says what comes then.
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
    /** Wakes the phone once its elapsed realtime is [atElapsedMillis], replacing any earlier wake-up. */
    fun schedule(atElapsedMillis: Long)

    /** Forgets the wake-up, an ended process's too; safe when none was set. */
    fun cancel()

    /** No wake-up: for components and tests that wait for no reminder. */
    object None : AutoPauseReminderAlarm {
        override fun schedule(atElapsedMillis: Long) = Unit

        override fun cancel() = Unit
    }
}

/** [AutoPauseReminderAlarm] on the platform [AlarmManager], delivered to [AutoPauseReminderReceiver]. */
@Singleton
internal class AndroidAutoPauseReminderAlarm @Inject constructor(@ApplicationContext private val context: Context) :
    AutoPauseReminderAlarm {
    private val alarmManager: AlarmManager? = context.getSystemService(AlarmManager::class.java)

    override fun schedule(atElapsedMillis: Long) {
        alarmManager?.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMillis, wakeUpIntent())
    }

    override fun cancel() {
        alarmManager?.cancel(wakeUpIntent())
    }

    /** Explicit and immutable: only [AutoPauseReminderReceiver] receives it, and nothing can change it. */
    private fun wakeUpIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, AutoPauseReminderReceiver::class.java)
            .setAction(AutoPauseReminderReceiver.ACTION_AUTO_PAUSE_REMINDER),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private companion object {
        const val REQUEST_CODE = 5103
    }
}
