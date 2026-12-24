package app.openhikes.core.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.openhikes.core.common.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Not exported: only [AndroidAutoPauseReminderAlarm]'s alarm reaches it. It reminds the hiker of the
 * Auto-Pause that goes on, and starts nothing: no recorder, no location, no service.
 *
 * Where none goes on here, the process that set the alarm may have ended, and the recording with it: it
 * is not paused any more, and walking on does not resume it. [InterruptedHikeNotice] says that, as
 * after a restart of the phone. Mostly it has been said by then, as Android starts the service of an
 * ended process again, and that took the alarm back. This is for the times that it does not.
 *
 * A hiker who stopped the app themselves is told nothing ([EndedProcesses]). Android leaves the alarm in
 * place then, and starts a process for it.
 */
@AndroidEntryPoint
class AutoPauseReminderReceiver : BroadcastReceiver() {
    @Inject
    lateinit var hikeReminderController: HikeReminderController

    @Inject
    lateinit var interruptedHikeNotice: InterruptedHikeNotice

    @Inject
    lateinit var endedProcesses: EndedProcesses

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_AUTO_PAUSE_REMINDER) deliver(goAsync())
    }

    /** The phone may sleep again, and Android may end the process, once [pendingResult] is finished. */
    internal fun deliver(pendingResult: PendingResult?) {
        applicationScope.launch {
            try {
                withTimeoutOrNull(LONGEST_CHECK) { remindOrTell() }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private suspend fun remindOrTell() {
        if (hikeReminderController.autoPauseReminderIsDue()) return
        if (!endedProcesses.didHikerStopTheApp()) interruptedHikeNotice.tellIfCutOff()
    }

    companion object {
        const val ACTION_AUTO_PAUSE_REMINDER = "app.openhikes.location.action.AUTO_PAUSE_REMINDER"

        /** Two files and one query; Android gives a receiver about ten seconds. */
        private val LONGEST_CHECK = 5.seconds
    }
}
