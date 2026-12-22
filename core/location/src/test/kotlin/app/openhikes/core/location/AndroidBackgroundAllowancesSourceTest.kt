package app.openhikes.core.location

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.BackgroundAllowances
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidBackgroundAllowancesSourceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val source = AndroidBackgroundAllowancesSource(app)

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun withNotificationsAllowedAndBatteryUnrestrictedEverythingIsAllowed() {
        assertThat(source.current()).isEqualTo(BackgroundAllowances.ALL)
    }

    @Test
    fun theNotificationPermissionNotGrantedReadsAsNotificationsOff() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertThat(source.current().notifications).isFalse()
    }

    @Test
    fun notificationsTurnedOffForTheAppReadAsOff() {
        shadowOf(notifications).setNotificationsEnabled(false)

        assertThat(source.current().notifications).isFalse()
    }

    @Test
    fun theFollowingChannelBlockedReadsAsNotificationsOff() {
        notifications.createNotificationChannel(
            NotificationChannel(
                RecordingNotificationBuilder.CHANNEL_ID,
                "Activity",
                NotificationManager.IMPORTANCE_NONE
            )
        )

        assertThat(source.current().notifications).isFalse()
    }

    @Test
    fun theSafetyAlertsBlockedAreToldApartFromWhatAWalkNeeds() {
        notifications.createNotificationChannel(
            NotificationChannel(
                AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID,
                "Safety",
                NotificationManager.IMPORTANCE_NONE
            )
        )

        assertThat(source.current())
            .isEqualTo(BackgroundAllowances(notifications = true, batteryUnrestricted = true, safetyAlerts = false))
    }

    @Test
    fun batteryUseRestrictedByTheHikerReadsAsRestricted() {
        shadowOf(app.getSystemService(ActivityManager::class.java)).setBackgroundRestricted(true)

        assertThat(source.current()).isEqualTo(BackgroundAllowances(notifications = true, batteryUnrestricted = false))
    }

    @Test
    fun theRestrictedStandbyBucketReadsAsRestricted() {
        shadowOf(app.getSystemService(UsageStatsManager::class.java))
            .setCurrentAppStandbyBucket(UsageStatsManager.STANDBY_BUCKET_RESTRICTED)

        assertThat(source.current().batteryUnrestricted).isFalse()
    }
}
