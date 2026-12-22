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
        val parsed = parseAction(intent) ?: return
        val pendingResult: PendingResult? = goAsync()
        applicationScope.launch {
            try {
                actionHandler.perform(parsed.second, parsed.first, NotificationActionDispatch.readTarget(intent))
            } finally {
                pendingResult?.finish()
            }
        }
    }

    internal fun dispatchIntentForTest(intent: Intent) {
        val (kind, action) = parseAction(intent) ?: return
        applicationScope.launch {
            actionHandler.perform(action, kind, NotificationActionDispatch.readTarget(intent))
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
