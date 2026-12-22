package app.openhikes.core.location

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.openhikes.core.common.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Wakes the phone when an arrival's confirmation is due to give up
 * ([app.openhikes.core.model.ArrivalConfirmation.GIVE_UP_AFTER_MILLIS]).
 *
 * The walk engine also gives up on a timer and on any fix after the time, but a coroutine's delay
 * counts only the time the phone is awake. A hiker who arrived home beside the trail puts the phone
 * down indoors, where GPS finds no fix to wake it, and the phone sleeps: without a wake-up the
 * confirmation and its notification would outlast the quarter hour by as long as the phone slept. An
 * inexact alarm that may run while idle is enough, and no exact-alarm permission is asked for: when
 * it rings some minutes late only the notification is late. GPS itself ends on time, because the
 * location request carries the same end
 * ([app.openhikes.core.model.RecordingEnergyProfile.endsAtElapsedMillis]).
 */
interface ArrivalGiveUpAlarm {
    /** Wakes the phone when its elapsed realtime is about [atElapsedMillis], replacing any earlier wake-up. */
    fun schedule(atElapsedMillis: Long)

    /** Forgets the wake-up; safe when none was set. */
    fun cancel()

    /** No wake-up: for components and tests that never confirm an arrival. */
    object None : ArrivalGiveUpAlarm {
        override fun schedule(atElapsedMillis: Long) = Unit

        override fun cancel() = Unit
    }
}

/** [ArrivalGiveUpAlarm] on the platform [AlarmManager], delivered to [ArrivalGiveUpReceiver]. */
@Singleton
internal class AndroidArrivalGiveUpAlarm @Inject constructor(@ApplicationContext private val context: Context) :
    ArrivalGiveUpAlarm {
    private val alarmManager: AlarmManager? = context.getSystemService(AlarmManager::class.java)

    override fun schedule(atElapsedMillis: Long) {
        alarmManager?.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMillis, wakeUpIntent())
    }

    override fun cancel() {
        alarmManager?.cancel(wakeUpIntent())
    }

    /** Explicit and immutable: only [ArrivalGiveUpReceiver] receives it, and nothing can change it. */
    private fun wakeUpIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, ArrivalGiveUpReceiver::class.java).setAction(ArrivalGiveUpReceiver.ACTION_GIVE_UP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private companion object {
        const val REQUEST_CODE = 5102
    }
}

/**
 * Not exported: only [AndroidArrivalGiveUpAlarm]'s alarm reaches it. It only ends an arrival whose
 * time is up ([TrailWalkController.giveUpArrivalIfDue]); it starts nothing.
 */
@AndroidEntryPoint
class ArrivalGiveUpReceiver : BroadcastReceiver() {
    @Inject
    lateinit var trailWalkController: TrailWalkController

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_GIVE_UP) return
        val pendingResult: PendingResult? = goAsync()
        applicationScope.launch {
            try {
                trailWalkController.giveUpArrivalIfDue()
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val ACTION_GIVE_UP = "app.openhikes.location.action.GIVE_UP_ARRIVAL"
    }
}
