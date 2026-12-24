package app.openhikes.core.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Not exported: only [AndroidAutoPauseReminderAlarm]'s alarm reaches it. It reminds the hiker of the
 * Auto-Pause the alarm was set for, if that still goes on, and starts nothing: no recorder, no
 * location, no service.
 *
 * The process may have begun for this alarm and know of no recording. What an ended one left is then
 * read from its journal, which stays as it is, for the hiker to open the app on.
 */
@AndroidEntryPoint
class AutoPauseReminderReceiver : BroadcastReceiver() {
    @Inject
    lateinit var hikeReminderController: HikeReminderController

    @Inject
    lateinit var journal: TrackJournal

    @Inject
    lateinit var clock: HikeClock

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        deliver(intent, goAsync())
    }

    /** The phone may sleep again, and Android may end the process, once [pendingResult] is finished. */
    internal fun deliver(intent: Intent, pendingResult: PendingResult?) {
        applicationScope.launch {
            try {
                pauseIn(intent)?.let { pause ->
                    withTimeoutOrNull(LONGEST_CHECK) {
                        hikeReminderController.autoPauseReminderIsDue(pause) { lastedOnDiskMillis(pause) }
                    }
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    /** For how long [pause] has gone on by what the journal holds, or `null` if it does not hold it open. */
    private suspend fun lastedOnDiskMillis(pause: RecordingAutoPause): Long? {
        val session = journal.openSession()?.takeIf { it.sessionId == pause.sessionId } ?: return null
        val isStillOpen = session.isPaused &&
            !session.isPausedByHiker &&
            session.pausedIntervals.last().startedAtEpochMillis == pause.stoppedAtEpochMillis
        return if (isStillOpen) {
            clock.epochMillisCarriedOnFrom(session.clockMark) - pause.stoppedAtEpochMillis
        } else {
            null
        }
    }

    companion object {
        const val ACTION_AUTO_PAUSE_REMINDER = "app.openhikes.location.action.AUTO_PAUSE_REMINDER"
        private const val EXTRA_SESSION_ID = "app.openhikes.location.extra.AUTO_PAUSED_SESSION_ID"
        private const val EXTRA_STOPPED_AT = "app.openhikes.location.extra.AUTO_PAUSED_SINCE_EPOCH_MILLIS"

        /** Two files and a notification; Android gives a receiver about ten seconds. */
        private val LONGEST_CHECK = 5.seconds

        /** What the alarm for [pause] sends; without one it is the same alarm still, to cancel it by. */
        internal fun intentFor(context: Context, pause: RecordingAutoPause?): Intent =
            Intent(context, AutoPauseReminderReceiver::class.java)
                .setAction(ACTION_AUTO_PAUSE_REMINDER)
                .apply {
                    if (pause != null) {
                        putExtra(EXTRA_SESSION_ID, pause.sessionId)
                        putExtra(EXTRA_STOPPED_AT, pause.stoppedAtEpochMillis)
                    }
                }

        private fun pauseIn(intent: Intent): RecordingAutoPause? {
            val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
            val isWhole = intent.action == ACTION_AUTO_PAUSE_REMINDER && intent.hasExtra(EXTRA_STOPPED_AT)
            return if (sessionId != null && isWhole) {
                RecordingAutoPause(sessionId, intent.getLongExtra(EXTRA_STOPPED_AT, 0L))
            } else {
                null
            }
        }
    }
}
