package app.openhikes.core.data

import android.app.NotificationManager
import android.content.Context

/**
 * Returns `true` when [channelId] can deliver notifications on Android: the channel is not
 * blocked (`IMPORTANCE_NONE`) and, if it belongs to a channel group, that group is not blocked.
 *
 * Callers must ensure the channel exists beforehand (for example via
 * [NotificationManager.createNotificationChannel], which leaves an existing channel's user-chosen
 * importance intact). A channel set to a silent importance such as `IMPORTANCE_LOW` or
 * `IMPORTANCE_MIN` is still enabled and returns `true`.
 */
fun Context.isNotificationChannelEnabled(channelId: String): Boolean {
    val manager = getSystemService(NotificationManager::class.java) ?: return true
    return manager.isNotificationChannelEnabled(channelId)
}

/**
 * Returns `true` when [channelId] is not blocked (`IMPORTANCE_NONE`) and its channel group, if
 * any, is not blocked. Returns `true` if [channelId] has not been created on this manager.
 */
fun NotificationManager.isNotificationChannelEnabled(channelId: String): Boolean {
    val channel = getNotificationChannel(channelId) ?: return true
    val groupBlocked = channel.group?.let { getNotificationChannelGroup(it)?.isBlocked == true } == true
    return channel.importance != NotificationManager.IMPORTANCE_NONE && !groupBlocked
}
