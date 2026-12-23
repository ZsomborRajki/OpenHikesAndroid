package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminder
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import app.openhikes.core.model.HikeReminderPolicy
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidHikeReminderNotifierTest {
    private lateinit var context: Application
    private lateinit var notificationManager: NotificationManager
    private val resumeScreen = HikeReminderResumeScreen { Intent().setClassName("app.openhikes", "ResumeScreen") }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        notificationManager = context.getSystemService(NotificationManager::class.java)
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun formatsResumeReminderCopyAcrossUnits() {
        val locale = Locale.US
        val resumeRec = HikeReminderFormatter.format(
            context = context,
            reminder = HikeReminder(
                kind = HikeReminderKind.RESUME_RECORDING,
                payload = HikeReminderPayload.ResumeRecording(movedMeters = 750.0, pausedForMillis = 12L * 60_000L)
            ),
            distanceUnit = DistanceUnit.METRIC,
            locale = locale
        )
        assertThat(resumeRec.title).isEqualTo("Still hiking?")
        assertThat(resumeRec.body).contains("12m")
        assertThat(resumeRec.body).contains("750 m")

        val resumeWalk = HikeReminderFormatter.format(
            context = context,
            reminder = HikeReminder(
                kind = HikeReminderKind.RESUME_WALK,
                payload = HikeReminderPayload.ResumeWalk(
                    hikeId = HikeId("h-1"),
                    trailTitle = "",
                    movedMeters = 1_609.344
                )
            ),
            distanceUnit = DistanceUnit.IMPERIAL,
            locale = locale
        )
        assertThat(resumeWalk.title).isEqualTo("Still on the trail?")
        assertThat(resumeWalk.body).contains("Your hike")
        assertThat(resumeWalk.body).contains("1.0 mi")
        assertThat(resumeWalk.hikeId).isEqualTo(HikeId("h-1"))
    }

    @Test
    fun formatsSafetyReminderCopyWithTimeZone() {
        val locale = Locale.US
        val offTrail = HikeReminderFormatter.format(
            context = context,
            reminder = HikeReminder(
                kind = HikeReminderKind.LEFT_THE_TRAIL,
                payload = HikeReminderPayload.LeftTheTrail(
                    hikeId = HikeId("h-2"),
                    trailTitle = "Ridge Loop",
                    offRouteMeters = 240.0
                )
            ),
            distanceUnit = DistanceUnit.METRIC,
            locale = locale
        )
        assertThat(offTrail.title).isEqualTo("Off the trail")
        assertThat(offTrail.body).isEqualTo("You’re about 240 m from Ridge Loop.")

        val finishMillis = Instant.parse("2026-10-15T17:45:00Z").toEpochMilli()
        val duskMillis = Instant.parse("2026-10-15T17:10:00Z").toEpochMilli()
        val afterDark = HikeReminderFormatter.format(
            context = context,
            reminder = HikeReminder(
                kind = HikeReminderKind.AFTER_DARK,
                payload = HikeReminderPayload.AfterDark(
                    hikeId = HikeId("h-2"),
                    trailTitle = "Ridge Loop",
                    finishAtEpochMillis = finishMillis,
                    civilDuskEpochMillis = duskMillis
                )
            ),
            distanceUnit = DistanceUnit.METRIC,
            timeZoneId = "UTC",
            locale = locale
        )
        assertThat(afterDark.title).isEqualTo("Finishing after dark")
        assertThat(afterDark.body).contains("Ridge Loop")
        assertThat(afterDark.body).contains("5:45")
        assertThat(afterDark.body).contains("5:10")
    }

    @Test
    fun postsSafetyAndActivityChannelsWithExpectedActionsAndWithdraws() = runTest {
        val notifier = AndroidHikeReminderNotifier(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            resumeScreen = resumeScreen,
            applicationScope = backgroundScope
        )
        assertThat(notifier.canPost()).isTrue()

        val safetyReminder = HikeReminder(
            kind = HikeReminderKind.LEFT_THE_TRAIL,
            payload = HikeReminderPayload.LeftTheTrail(HikeId("walk-1"), "Ridge Loop", 220.0)
        )
        assertThat(notifier.post(safetyReminder, DistanceUnit.METRIC)).isTrue()

        val safetyNotification = shadowOf(notificationManager)
            .getNotification(HikeReminderKind.LEFT_THE_TRAIL.notificationId)
        assertThat(safetyNotification).isNotNull()
        assertThat(safetyNotification.channelId).isEqualTo(AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID)
        assertThat(NotificationCompat.getActionCount(safetyNotification)).isEqualTo(0)
        val openWalkIntent = shadowOf(safetyNotification.contentIntent).savedIntent
        assertThat(openWalkIntent.getStringExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID))
            .isEqualTo("walk-1")
        assertThat(openWalkIntent.hasCategory(Intent.CATEGORY_LAUNCHER)).isFalse()

        val reminded = LiveUpdateActionTarget.Recording("rec-1")
        val resumeReminder = HikeReminder(
            kind = HikeReminderKind.RESUME_RECORDING,
            payload = HikeReminderPayload.ResumeRecording(movedMeters = 620.0, pausedForMillis = 600_000L),
            target = reminded
        )
        assertThat(notifier.post(resumeReminder, DistanceUnit.METRIC)).isTrue()

        val resumeNotification = shadowOf(notificationManager)
            .getNotification(HikeReminderKind.RESUME_RECORDING.notificationId)
        assertThat(resumeNotification.channelId).isEqualTo(AndroidHikeReminderNotifier.CHANNEL_ACTIVITY_ID)
        assertThat(NotificationCompat.getActionCount(resumeNotification)).isEqualTo(1)
        val action = NotificationCompat.getAction(resumeNotification, 0)
        assertThat(action?.title?.toString()).isEqualTo("Resume")
        // Resume opens the app, which alone can say why an outing does not go on.
        val resumeIntent = shadowOf(action?.actionIntent)
        assertThat(resumeIntent.isActivity).isTrue()
        assertThat(resumeIntent.isImmutable).isTrue()
        assertThat(resumeIntent.savedIntent.component).isEqualTo(resumeScreen.activity().component)
        assertThat(HikeReminderResumeScreen.targetOf(resumeIntent.savedIntent)).isEqualTo(reminded)

        notifier.withdraw(HikeReminderKind.RESUME_RECORDING)
        assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.RESUME_RECORDING.notificationId))
            .isNull()
    }

    @Test
    fun pauseIsABroadcastThatNamesItsRecording() = runTest {
        val notifier = AndroidHikeReminderNotifier(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            resumeScreen = resumeScreen,
            applicationScope = backgroundScope
        )
        val reminded = LiveUpdateActionTarget.Recording("rec-1")
        val reminder = HikeReminder(
            kind = HikeReminderKind.PAUSE_RECORDING,
            payload = HikeReminderPayload.PauseRecording(HikeReminderPolicy.STILL_FOR_MILLIS),
            target = reminded
        )
        assertThat(notifier.post(reminder, DistanceUnit.METRIC)).isTrue()

        val posted = shadowOf(notificationManager).getNotification(HikeReminderKind.PAUSE_RECORDING.notificationId)
        val pauseIntent = shadowOf(NotificationCompat.getAction(posted, 0)?.actionIntent)
        assertThat(pauseIntent.isBroadcast).isTrue()
        assertThat(pauseIntent.savedIntent.action).isEqualTo(HikeReminderActionReceiver.ACTION_REMINDER_BUTTON)
        assertThat(pauseIntent.savedIntent.getStringExtra(HikeReminderActionReceiver.EXTRA_REMINDER_KIND))
            .isEqualTo(HikeReminderKind.PAUSE_RECORDING.storageKey)
        assertThat(pauseIntent.savedIntent.getStringExtra(HikeReminderActionReceiver.EXTRA_REMINDER_ACTION))
            .isEqualTo("pause")
        assertThat(NotificationActionDispatch.readTarget(pauseIntent.savedIntent)).isEqualTo(reminded)
    }

    @Test
    fun delayedLongAutoPauseWaitsForDelayCancelsOnWithdrawAndPostsImmediatelyWhenOverdue() = runTest {
        val notifier = AndroidHikeReminderNotifier(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            resumeScreen = resumeScreen,
            applicationScope = backgroundScope
        )
        val reminder = HikeReminder(
            kind = HikeReminderKind.LONG_AUTO_PAUSE,
            payload = HikeReminderPayload.LongAutoPause(HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS),
            delayMillis = 25L * 60_000L
        )
        assertThat(notifier.post(reminder, DistanceUnit.METRIC)).isTrue()
        runCurrent()
        assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.LONG_AUTO_PAUSE.notificationId))
            .isNull()

        // Withdrawing before deadline cancels delivery.
        advanceTimeBy(10L * 60_000L)
        notifier.withdraw(HikeReminderKind.LONG_AUTO_PAUSE)
        advanceTimeBy(20L * 60_000L)
        runCurrent()
        assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.LONG_AUTO_PAUSE.notificationId))
            .isNull()

        // Scheduling again and letting the full delay pass delivers the notification.
        assertThat(notifier.post(reminder, DistanceUnit.METRIC)).isTrue()
        advanceTimeBy(25L * 60_000L)
        runCurrent()
        val delivered: Notification? = shadowOf(notificationManager)
            .getNotification(HikeReminderKind.LONG_AUTO_PAUSE.notificationId)
        assertThat(delivered).isNotNull()
        assertThat(NotificationCompat.getActionCount(delivered!!)).isEqualTo(0)

        // Overdue delay (<= 0) delivers immediately.
        notifier.withdraw(HikeReminderKind.LONG_AUTO_PAUSE)
        assertThat(notifier.post(reminder.copy(delayMillis = -1_000L), DistanceUnit.METRIC)).isTrue()
        assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.LONG_AUTO_PAUSE.notificationId))
            .isNotNull()
    }

    @Test
    fun refusesDeliveryWhenPermissionDeniedOrUiTesting() = runTest {
        val uiTestNotifier = AndroidHikeReminderNotifier(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(isUiTesting = true)),
            resumeScreen = resumeScreen,
            applicationScope = backgroundScope
        )
        assertThat(uiTestNotifier.canPost()).isFalse()

        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val prodNotifier = AndroidHikeReminderNotifier(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            resumeScreen = resumeScreen,
            applicationScope = backgroundScope
        )
        assertThat(prodNotifier.canPost()).isFalse()
        assertThat(
            prodNotifier.post(
                HikeReminder(
                    kind = HikeReminderKind.PAUSE_RECORDING,
                    payload = HikeReminderPayload.PauseRecording(HikeReminderPolicy.STILL_FOR_MILLIS)
                ),
                DistanceUnit.METRIC
            )
        ).isFalse()
    }

    @Test
    fun blockedSafetyChannelRefusesPostAndRetriesDuskAlertOnceChannelReenabled() = runTest {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID,
                "Trail Safety Alerts",
                NotificationManager.IMPORTANCE_NONE
            )
        )
        val notifier = AndroidHikeReminderNotifier(
            context = context,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            resumeScreen = resumeScreen,
            applicationScope = backgroundScope
        )
        val startMillis = Instant.parse("2026-10-15T16:00:00Z").toEpochMilli()
        val duskMillis = Instant.parse("2026-10-15T17:10:00Z").toEpochMilli()
        val finishMillis = Instant.parse("2026-10-15T17:45:00Z").toEpochMilli()
        val afterDark = HikeReminder(
            kind = HikeReminderKind.AFTER_DARK,
            payload = HikeReminderPayload.AfterDark(HikeId("walk-1"), "Ridge Loop", finishMillis, duskMillis)
        )
        val resumeRec = HikeReminder(
            kind = HikeReminderKind.RESUME_RECORDING,
            payload = HikeReminderPayload.ResumeRecording(movedMeters = 600.0, pausedForMillis = 600_000L)
        )

        assertThat(notifier.canPost()).isTrue()
        assertThat(notifier.canPost(HikeReminderKind.AFTER_DARK)).isFalse()
        assertThat(notifier.post(afterDark, DistanceUnit.METRIC, "Europe/Berlin")).isFalse()
        assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.AFTER_DARK.notificationId)).isNull()
        assertThat(notifier.post(resumeRec, DistanceUnit.METRIC)).isTrue()

        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val controller = DefaultHikeReminderController(
                notifier = notifier,
                userSettingsRepository = LocalFakeUserSettingsRepository(),
                clock = HikeClock(TestClock(Instant.ofEpochMilli(startMillis))),
                applicationScope = scope
            )
            controller.walkFinishEstimated(
                finishAtEpochMillis = finishMillis,
                civilDuskEpochMillis = duskMillis,
                hikeId = HikeId("walk-1"),
                trailTitle = "Ridge Loop",
                atEpochMillis = startMillis,
                timeZoneId = "Europe/Berlin"
            )
            controller.settle()
            assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.AFTER_DARK.notificationId))
                .isNull()

            notificationManager.getNotificationChannel(AndroidHikeReminderNotifier.CHANNEL_SAFETY_ID)
                .importance = NotificationManager.IMPORTANCE_HIGH
            controller.onAppForegrounded()
            controller.settle()
            assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.AFTER_DARK.notificationId))
                .isNotNull()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun withdrawDuringDelayedDeliveryPermissionCheckPreventsStaleBanner() = runTest {
        var permissionChecks = 0
        lateinit var notifier: AndroidHikeReminderNotifier
        val interceptingContext = object : ContextWrapper(context) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
                if (permission == Manifest.permission.POST_NOTIFICATIONS) {
                    permissionChecks += 1
                    if (permissionChecks == 2) {
                        notifier.withdraw(HikeReminderKind.LONG_AUTO_PAUSE)
                    }
                }
                return super.checkPermission(permission, pid, uid)
            }
        }
        notifier = AndroidHikeReminderNotifier(
            context = interceptingContext,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            resumeScreen = resumeScreen,
            applicationScope = backgroundScope
        )
        val reminder = HikeReminder(
            kind = HikeReminderKind.LONG_AUTO_PAUSE,
            payload = HikeReminderPayload.LongAutoPause(HikeReminderPolicy.AUTO_PAUSED_FOR_MILLIS),
            delayMillis = 25L * 60_000L
        )
        assertThat(notifier.post(reminder, DistanceUnit.METRIC)).isTrue()
        advanceTimeBy(25L * 60_000L)
        runCurrent()
        assertThat(permissionChecks).isEqualTo(2)
        assertThat(shadowOf(notificationManager).getNotification(HikeReminderKind.LONG_AUTO_PAUSE.notificationId))
            .isNull()
    }
}
