package app.openhikes.core.location

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ApplicationExitInfo
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** What Android remembers of how the app's earlier processes ended. */
interface EndedProcesses {
    /**
     * Whether the hiker themselves stopped the app under its last outing, by *Stop* in the list of active
     * apps: nothing of it may run then ([RecordingForegroundService]).
     */
    fun didHikerStopTheApp(): Boolean
}

/**
 * [EndedProcesses] from [ActivityManager.getHistoricalProcessExitReasons].
 *
 * Android gives the same reason, [ApplicationExitInfo.REASON_USER_REQUESTED], for *Stop* and for an app
 * swiped away from the recent ones. It does not end a process with a foreground service for a swipe
 * though. So the process that counts is the last that had one, or was on screen, and not one that
 * Android began since for a widget or a broadcast.
 */
internal class AndroidEndedProcesses @Inject constructor(@ApplicationContext private val context: Context) :
    EndedProcesses {
    override fun didHikerStopTheApp(): Boolean = context.getSystemService(ActivityManager::class.java)
        ?.getHistoricalProcessExitReasons(null, 0, 0)
        .orEmpty()
        .firstOrNull { it.importance <= IMPORTANCE_FOREGROUND_SERVICE }
        ?.reason == ApplicationExitInfo.REASON_USER_REQUESTED
}
