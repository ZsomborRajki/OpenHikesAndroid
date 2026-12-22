package app.openhikes.core.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Internal receiver for the Pause button of a hike reminder, which acts without bringing the app to
 * the foreground. Resume opens the app instead: see [HikeReminderResumeScreen].
 */
@AndroidEntryPoint
class HikeReminderActionReceiver : BroadcastReceiver() {
    @Inject
    lateinit var actionHandler: HikeReminderActionHandler

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        deliver(intent, goAsync())
    }

    /** Android may end the process once [pendingResult] is finished, so that waits for the button's work. */
    internal fun deliver(intent: Intent, pendingResult: PendingResult?) {
        applicationScope.launch {
            try {
                parseAction(intent)?.let { (kind, action) ->
                    actionHandler.perform(action, kind, NotificationActionDispatch.readTarget(intent))
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun parseAction(intent: Intent): Pair<HikeReminderKind, HikeReminderAction>? {
        val kind = if (intent.action == ACTION_REMINDER_BUTTON) {
            HikeReminderKind.fromStorageKey(intent.getStringExtra(EXTRA_REMINDER_KIND))
        } else {
            null
        }
        val action = HikeReminderAction.fromWireValue(intent.getStringExtra(EXTRA_REMINDER_ACTION))
        return if (kind != null && action != null) kind to action else null
    }

    companion object {
        const val ACTION_REMINDER_BUTTON = "app.openhikes.location.action.REMINDER_BUTTON"
        const val EXTRA_REMINDER_KIND = "app.openhikes.location.extra.REMINDER_KIND"
        const val EXTRA_REMINDER_ACTION = "app.openhikes.location.extra.REMINDER_ACTION"
    }
}
