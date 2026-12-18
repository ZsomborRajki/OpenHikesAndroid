package app.openhikes.core.location

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.openhikes.core.model.BackgroundAllowances
import app.openhikes.core.model.BackgroundAllowancesSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Reads [BackgroundAllowances] from Android: whether OpenHikes may post notifications on the two
 * channels a walk started with the app closed uses (the ongoing following notification, and the
 * *You're at* notice it falls back to), and whether the hiker restricted its battery use, either
 * themselves (*Restricted* in the app's battery settings) or by Android putting a rarely used app
 * in the restricted standby bucket. A channel not created yet is not blocked.
 */
internal class AndroidBackgroundAllowancesSource @Inject constructor(@ApplicationContext private val context: Context) :
    BackgroundAllowancesSource {
    override fun current(): BackgroundAllowances = BackgroundAllowances(
        notifications = notificationsAllowed(),
        batteryUnrestricted = !batteryRestricted()
    )

    private fun notificationsAllowed(): Boolean {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val manager = context.getSystemService(NotificationManager::class.java)
        val channelsOpen = WALK_CHANNEL_IDS.none { id ->
            manager?.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE
        }
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled() && channelsOpen
    }

    private fun batteryRestricted(): Boolean {
        val restrictedByHiker = context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        val restrictedBucket = context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket ==
            UsageStatsManager.STANDBY_BUCKET_RESTRICTED
        return restrictedByHiker || restrictedBucket
    }

    private companion object {
        val WALK_CHANNEL_IDS = listOf(
            RecordingNotificationBuilder.CHANNEL_ID,
            AndroidHikeReminderNotifier.CHANNEL_ACTIVITY_ID
        )
    }
}
