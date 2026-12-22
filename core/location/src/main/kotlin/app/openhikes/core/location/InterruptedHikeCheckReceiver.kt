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
 * Tells the hiker of a hike that a restart of the phone or an update of OpenHikes cut off. Android
 * starts no service again after either, and both take the app's notifications down. Nothing is
 * recorded or followed from here: the hike goes on, or is saved, once the hiker opens the app.
 */
@AndroidEntryPoint
class InterruptedHikeCheckReceiver : BroadcastReceiver() {
    @Inject
    lateinit var notice: InterruptedHikeNotice

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in CHECKED_AFTER) return
        val pendingResult: PendingResult? = goAsync()
        applicationScope.launch {
            try {
                withTimeoutOrNull(LONGEST_CHECK) { notice.tellIfCutOff() }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private companion object {
        val CHECKED_AFTER = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)

        /** Two files and one query; Android gives a receiver about ten seconds. */
        val LONGEST_CHECK = 5.seconds
    }
}
