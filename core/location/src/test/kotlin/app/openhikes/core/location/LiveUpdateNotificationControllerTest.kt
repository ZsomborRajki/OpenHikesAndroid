package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveUpdateNotificationControllerTest {
    private lateinit var context: Context
    private lateinit var clock: TestClock
    private lateinit var poster: RecordingTestPoster
    private lateinit var controller: LiveUpdateNotificationController

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clock = TestClock()
        poster = RecordingTestPoster()
        controller = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(context),
            poster = poster,
            clock = clock
        )
    }

    @Test
    @Config(sdk = [35, 36])
    fun rapidResumeAndFirstFixReplaceThePausedControlsWithoutAnotherUpdate() {
        val active = LiveUpdatePayload(
            LiveUpdateKind.RECORDING,
            "rec",
            "Ridge",
            LiveUpdateRunState.RECORDING,
            100.0,
            timerStartEpochMillis = clock.nowEpochMillis()
        )
        controller.onRecordingUpdate(active)
        for (pause in listOf(LiveUpdateRunState.PAUSED, LiveUpdateRunState.AUTO_PAUSED)) {
            clock.advanceBy(Duration.ofSeconds(1))
            controller.onRecordingUpdate(active.copy(runState = pause))
            assertControls("Resume", ticking = false)
            clock.advanceBy(Duration.ofSeconds(1))
            controller.onRecordingUpdate(active)
            assertControls("Pause", ticking = true)
        }
        controller.onRecordingUpdate(active.copy(runState = LiveUpdateRunState.PAUSED))
        val locating = active.copy(runState = LiveUpdateRunState.FINDING_GPS, timerStartEpochMillis = null)
        controller.onRecordingUpdate(locating)
        assertControls("Pause", ticking = false)
        controller.onRecordingUpdate(active)
        assertControls("Pause", ticking = true)
        controller.endRecording()
        assertThat(poster.cancelCount).isEqualTo(1)
    }

    @Test
    fun followingResumeRestoresTheClockAndPauseActionImmediately() {
        val walking = LiveUpdatePayload(
            LiveUpdateKind.FOLLOWING,
            "walk",
            "Ridge",
            LiveUpdateRunState.FOLLOWING,
            100.0,
            timerStartEpochMillis = clock.nowEpochMillis(),
            actionTarget = LiveUpdateActionTarget.Walk(HikeId("trail"), 1_000L, "walk")
        )
        controller.onFollowingUpdate(walking)
        controller.onFollowingUpdate(walking.copy(runState = LiveUpdateRunState.PAUSED))
        assertControls("Resume", ticking = false)
        controller.onFollowingUpdate(walking)
        assertControls("Pause", ticking = true)
    }

    @Test
    fun aRouteFlipAfterTheClockIsPutBackWaitsItsTenSecondsAndNoLonger() {
        val onRoute = THUMSEE_WALK.copy(timerStartEpochMillis = clock.nowEpochMillis())
        controller.onFollowingUpdate(onRoute)
        controller.onFollowingUpdate(onRoute.copy(isOnRoute = false))
        assertThat(poster.posted).hasSize(2)

        clock.set(clock.now().minusSeconds(3_600L))
        val putRight = onRoute.copy(timerStartEpochMillis = clock.nowEpochMillis())
        controller.onFollowingUpdate(putRight.copy(isOnRoute = false))
        assertThat(poster.posted).hasSize(3)

        clock.advanceBy(Duration.ofMillis(9_999L))
        controller.onFollowingUpdate(putRight)
        assertThat(poster.posted).hasSize(3)
        clock.advanceBy(Duration.ofMillis(1L))
        controller.onFollowingUpdate(putRight)
        assertThat(poster.posted).hasSize(4)
    }

    @Test
    fun allowingNotificationsPartwayPostsTheHikeAgainAndNothingWithoutOne() {
        controller.onNotificationsAllowed()
        assertThat(poster.posted).isEmpty()

        poster.allowsNotifications = false
        controller.onRecordingUpdate(RIDGE_RECORDING)
        poster.allowsNotifications = true
        // A hiker at rest: the same update again posts nothing by itself.
        controller.onRecordingUpdate(RIDGE_RECORDING)
        assertThat(poster.posted).isEmpty()

        controller.onNotificationsAllowed()
        assertThat(poster.posted.single().first).isEqualTo(RecordingNotificationBuilder.NOTIFICATION_ID)
        controller.onNotificationsAllowed()
        assertThat(poster.posted).hasSize(1)

        controller.endRecording()
        controller.onNotificationsAllowed()
        assertThat(poster.posted).hasSize(1)
        assertThat(poster.shown).isNull()
    }

    @Test
    fun inAndroidsOwnShadeTheHikeShowsOnceNotificationsAreAllowed() {
        val app = shadowOf(context as Application)
        val shade = context.getSystemService(NotificationManager::class.java)
        app.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        controller = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(context),
            poster = AndroidNotificationPoster(context),
            clock = clock
        )
        controller.onRecordingUpdate(RIDGE_RECORDING)
        assertThat(shade.activeNotifications).isEmpty()

        app.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        controller.onNotificationsAllowed()
        assertThat(shade.activeNotifications.single().id).isEqualTo(RecordingNotificationBuilder.NOTIFICATION_ID)

        controller.endRecording()
        assertThat(shade.activeNotifications).isEmpty()
    }

    @Test
    fun aNotificationAndroidTookDownWhileTheyWereOffComesBackOnceAllowed() {
        controller.onRecordingUpdate(RIDGE_RECORDING)
        poster.shown = null

        controller.onNotificationsAllowed()

        assertThat(titleShown()).isEqualTo("Ridge")
    }

    @Test
    fun aWalkThatEndsWhileItsNotificationIsPostedAgainLeavesNoneBehind() {
        poster.allowsNotifications = false
        controller.onFollowingUpdate(THUMSEE_WALK)
        poster.allowsNotifications = true
        val ending = Thread { controller.endFollowing() }
        poster.beforePost = {
            poster.beforePost = {}
            ending.start()
            // The ending has either run in full or is held back by the posting under way.
            while (ending.isAlive && ending.state != Thread.State.BLOCKED) Thread.onSpinWait()
        }

        controller.onNotificationsAllowed()
        ending.join()

        assertThat(poster.shown).isNull()
        assertThat(poster.cancelCount).isEqualTo(1)
        controller.onNotificationsAllowed()
        assertThat(poster.shown).isNull()
    }

    @Test
    fun ofARecordingAndATrailTheRecordingIsPostedAgainAlsoAfterTheTrailEnds() {
        poster.allowsNotifications = false
        controller.onFollowingUpdate(THUMSEE_WALK)
        controller.onRecordingUpdate(RIDGE_RECORDING)
        poster.allowsNotifications = true

        controller.onNotificationsAllowed()
        assertThat(titleShown()).isEqualTo("Ridge")

        controller.endFollowing()
        assertThat(titleShown()).isEqualTo("Ridge")
        poster.shown = null
        controller.onNotificationsAllowed()
        assertThat(titleShown()).isEqualTo("Ridge")
    }

    @Test
    fun aWalkHandedToARecordingIsNeverPostedAgain() {
        poster.allowsNotifications = false
        controller.onFollowingUpdate(THUMSEE_WALK)
        controller.endFollowing()
        poster.allowsNotifications = true

        controller.onNotificationsAllowed()
        assertThat(poster.posted).isEmpty()

        controller.onRecordingUpdate(RIDGE_RECORDING)
        poster.shown = null
        controller.onNotificationsAllowed()
        assertThat(titleShown()).isEqualTo("Ridge")
        controller.endRecording()
        assertThat(poster.shown).isNull()
    }

    @Test
    fun theServiceComingUpAfterItsOutingEndedBringsNothingBack() {
        // A start refused before the service came up: it has to show something as it stops.
        controller.buildInitialForegroundNotification(title = "Starting Hike")
        controller.onNotificationsAllowed()
        assertThat(poster.posted).isEmpty()

        controller.onFollowingUpdate(THUMSEE_WALK)
        assertThat(titleShown()).isEqualTo("Thumsee Loop")
        controller.endFollowing()
        controller.buildInitialFollowingForegroundNotification(THUMSEE_WALK)
        controller.onNotificationsAllowed()
        assertThat(poster.shown).isNull()

        controller.onRecordingUpdate(RIDGE_RECORDING)
        controller.endRecording()
        assertThat(poster.shown).isNull()
    }

    @Test
    fun aRecordingTriedAgainAfterItFailedShowsItsNotificationAgain() {
        controller.onRecordingUpdate(RIDGE_RECORDING)
        controller.endRecording()

        controller.buildInitialForegroundNotification("Ridge", RIDGE_RECORDING.sessionId, RIDGE_RECORDING)
        controller.onRecordingUpdate(RIDGE_RECORDING)

        assertThat(titleShown()).isEqualTo("Ridge")
    }

    private fun titleShown(): String? = poster.shown?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun assertControls(action: String, ticking: Boolean) {
        val notification = poster.posted.last().second
        assertThat(notification.actions.single().title.toString()).isEqualTo(action)
        assertThat(notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)).isEqualTo(ticking)
    }

    @Test
    fun buildsAndroid16ProgressStyleWithPromotedFlagAndNoRemoteViews() {
        controller.onRecordingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = "rec-1",
                title = "Morning Hike – Jun 15, 2026",
                runState = LiveUpdateRunState.RECORDING,
                distanceMeters = 1_250.0,
                elevationGainMeters = 140.0,
                timerStartEpochMillis = clock.now().toEpochMilli()
            )
        )

        val (_, notification) = poster.posted.single()
        @Suppress("DEPRECATION")
        assertThat(notification.contentView).isNull()
        @Suppress("DEPRECATION")
        assertThat(notification.bigContentView).isNull()
        assertThat(notification.extras.getBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING)).isTrue()
        assertThat(notification.extras.getString(Notification.EXTRA_TEMPLATE))
            .isEqualTo("android.app.Notification\$ProgressStyle")
        assertThat(notification.flags and Notification.FLAG_ONGOING_EVENT).isNotEqualTo(0)

        val actionTitles = (0 until NotificationCompat.getActionCount(notification))
            .mapNotNull { index -> NotificationCompat.getAction(notification, index)?.title?.toString() }
        assertThat(actionTitles).containsExactly("Pause")
    }

    @Test
    fun pausedNotificationExposesResumeActionOnlyAndRespectsPromotedToggle() {
        controller.onRecordingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = "rec-2",
                title = "Afternoon Hike",
                runState = LiveUpdateRunState.PAUSED,
                distanceMeters = 800.0
            )
        )
        val pausedNotification = poster.posted.last().second
        val pausedActions = (0 until NotificationCompat.getActionCount(pausedNotification))
            .mapNotNull { index -> NotificationCompat.getAction(pausedNotification, index)?.title?.toString() }
        assertThat(pausedActions).containsExactly("Resume")

        controller.onPreferencesChanged(liveUpdatesEnabled = false, distanceUnit = DistanceUnit.IMPERIAL)
        val updated = poster.posted.last().second
        assertThat(updated.extras.getBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING)).isFalse()
    }

    @Test
    fun recordingOutranksFollowingAndRestoresFollowingOnRecordingEnd() {
        controller.onFollowingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = "follow-1",
                title = "Thumsee Loop",
                runState = LiveUpdateRunState.FOLLOWING,
                distanceMeters = 450.0,
                progressPercent = 25
            )
        )
        assertThat(poster.posted).hasSize(1)

        clock.advanceBy(Duration.ofSeconds(1))
        controller.onRecordingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = "rec-1",
                title = "Live Recording",
                runState = LiveUpdateRunState.RECORDING,
                distanceMeters = 100.0
            )
        )
        assertThat(poster.posted).hasSize(2)
        assertThat(poster.posted.last().second.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Live Recording")

        clock.advanceBy(Duration.ofSeconds(25))
        controller.onFollowingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = "follow-1",
                title = "Thumsee Loop",
                runState = LiveUpdateRunState.FOLLOWING,
                distanceMeters = 900.0,
                progressPercent = 45
            )
        )
        assertThat(poster.posted).hasSize(2)

        controller.endRecording()
        assertThat(poster.posted).hasSize(3)
        assertThat(poster.posted.last().second.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Thumsee Loop")

        controller.endFollowing()
        assertThat(poster.cancelCount).isEqualTo(1)
    }

    @Test
    fun buildInitialForegroundNotificationPreservesActiveSessionPayloadAndChronometer() {
        val startMillis = clock.now().toEpochMilli()
        controller.onRecordingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = "rec-resume-1",
                title = "Morning Hike – Jun 15, 2026",
                runState = LiveUpdateRunState.RECORDING,
                distanceMeters = 1_250.0,
                elevationGainMeters = 140.0,
                timerStartEpochMillis = startMillis
            )
        )

        val foregroundNotification = controller.buildInitialForegroundNotification(
            title = "Morning Hike – Jun 15, 2026",
            sessionId = "rec-resume-1"
        )

        assertThat(foregroundNotification.extras.getString(Notification.EXTRA_SUB_TEXT)).isEqualTo("Recording")
        assertThat(foregroundNotification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            .contains("1.2 km")
        assertThat(foregroundNotification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)).isTrue()
        assertThat(foregroundNotification.extras.getBoolean(Notification.EXTRA_SHOW_WHEN)).isTrue()
        assertThat(foregroundNotification.`when`).isEqualTo(startMillis)
    }

    @Test
    fun followingNotificationShowsEtaProgressAndPauseResumeOnlyWithoutDestructiveEnd() {
        val following = controller.buildInitialFollowingForegroundNotification(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = "walk-h1-1000",
                title = "Thumsee Loop",
                runState = LiveUpdateRunState.FOLLOWING,
                distanceMeters = 3_200.0,
                progressPercent = 42,
                remainingSeconds = 2_700.0,
                hikeId = "h1",
                actionTarget = LiveUpdateActionTarget.Walk(HikeId("h1"), startedAtEpochMillis = 1_000L, walkId = "w1")
            )
        )
        assertThat(following.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).contains("3.2 km left")
        assertThat(following.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).contains("45m")
        val actions = (0 until NotificationCompat.getActionCount(following))
            .mapNotNull { index -> NotificationCompat.getAction(following, index)?.title?.toString() }
        assertThat(actions).containsExactly("Pause")
    }

    @Test
    fun nearTheTrailSaysFollowingStartsWhenYouSetOffWithNotNowAndNoPromotion() {
        val near = controller.buildInitialFollowingForegroundNotification(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = "arrival-h1-arr-1",
                title = "Thumsee Loop",
                runState = LiveUpdateRunState.NEAR_TRAIL,
                distanceMeters = 0.0,
                hikeId = "h1",
                actionTarget = LiveUpdateActionTarget.Arrival(HikeId("h1"), arrivalId = "arr-1")
            )
        )

        assertThat(near.extras.getCharSequence(Notification.EXTRA_TITLE).toString()).isEqualTo("Thumsee Loop")
        assertThat(near.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            .isEqualTo("Following starts when you set off.")
        assertThat(near.extras.getBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING)).isFalse()
        assertThat(NotificationCompat.getActionCount(near)).isEqualTo(1)
        assertThat(NotificationCompat.getAction(near, 0)?.title.toString()).isEqualTo("Not Now")
    }

    @Test
    @Config(sdk = [35, 36])
    fun arrivalTapKeepsItsOwnTargetAfterAnotherArrivalOnTheSameTrailAndOrdinaryUpdates() {
        val builder = RecordingNotificationBuilder(context)
        val walk = THUMSEE_WALK.copy(hikeId = "thumsee")
        fun arrival(id: String) = walk.copy(
            sessionId = "arrival-thumsee-$id",
            runState = LiveUpdateRunState.NEAR_TRAIL,
            actionTarget = LiveUpdateActionTarget.Arrival(HikeId("thumsee"), id)
        )
        fun tap(payload: LiveUpdatePayload) =
            checkNotNull(builder.build(payload, DistanceUnit.METRIC, requestPromoted = false).contentIntent)

        val first = tap(arrival("first"))
        val second = tap(arrival("second"))
        val arrivalKey = RecordingForegroundService.EXTRA_ARRIVAL_ID
        assertThat(shadowOf(first).savedIntent.getStringExtra(arrivalKey)).isEqualTo("first")
        assertThat(first).isNotEqualTo(second)
        assertThat(tap(walk)).isNotEqualTo(second)
        assertThat(tap(RIDGE_RECORDING)).isNotEqualTo(second)
        assertThat(shadowOf(second).savedIntent.getStringExtra(arrivalKey)).isEqualTo("second")
        assertThat(shadowOf(first).savedIntent.getStringExtra(RecordingForegroundService.EXTRA_OPEN_WALK_HIKE_ID))
            .isEqualTo("thumsee")
    }

    @Test
    fun pendingStartupAndUntargetedNotificationsExposeNoActionButtons() {
        val pendingStartup = controller.buildInitialForegroundNotification(title = "Starting Hike")
        assertThat(pendingStartup.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Starting Hike")
        assertThat(NotificationCompat.getActionCount(pendingStartup)).isEqualTo(0)

        val builder = RecordingNotificationBuilder(context)
        val walkPayload = LiveUpdatePayload(
            kind = LiveUpdateKind.FOLLOWING,
            sessionId = "walk-h1",
            title = "Thumsee Loop",
            runState = LiveUpdateRunState.FOLLOWING,
            distanceMeters = 1_000.0,
            hikeId = "h1"
        )
        val untargetedWalk = builder.build(walkPayload, DistanceUnit.METRIC, requestPromoted = true)
        val unnamedWalk = builder.build(
            walkPayload.copy(actionTarget = LiveUpdateActionTarget.Walk(HikeId("h1"), 1_000L, walkId = " ")),
            DistanceUnit.METRIC,
            requestPromoted = true
        )
        val untargetedArrival = builder.build(
            LiveUpdatePayload(
                kind = LiveUpdateKind.FOLLOWING,
                sessionId = "arrival-h1",
                title = "Ridge Trail",
                runState = LiveUpdateRunState.NEAR_TRAIL,
                distanceMeters = 0.0,
                hikeId = "h1"
            ),
            DistanceUnit.METRIC,
            requestPromoted = false
        )

        for (walk in listOf(untargetedWalk, unnamedWalk)) {
            assertThat(walk.extras.getCharSequence(Notification.EXTRA_TITLE).toString()).isEqualTo("Thumsee Loop")
            assertThat(walk.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).contains("1.0 km left")
            assertThat(NotificationCompat.getActionCount(walk)).isEqualTo(0)
        }
        assertThat(untargetedArrival.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo("Ridge Trail")
        assertThat(untargetedArrival.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            .isEqualTo("Following starts when you set off.")
        assertThat(NotificationCompat.getActionCount(untargetedArrival)).isEqualTo(0)
    }

    @Test
    fun distinctOutingsProduceDistinctPendingIntentsWhoseTargetsDoNotOverwriteEarlierOnes() {
        val builder = RecordingNotificationBuilder(context)
        fun walkAction(walkId: String) = checkNotNull(
            NotificationCompat.getAction(
                builder.build(
                    payload = LiveUpdatePayload(
                        kind = LiveUpdateKind.FOLLOWING,
                        sessionId = walkId,
                        title = "Thumsee Loop",
                        runState = LiveUpdateRunState.FOLLOWING,
                        distanceMeters = 1_000.0,
                        hikeId = "h1",
                        // Both walks of the trail began at the same clock time.
                        actionTarget = LiveUpdateActionTarget.Walk(HikeId("h1"), 1_000L, walkId)
                    ),
                    distanceUnit = DistanceUnit.METRIC,
                    requestPromoted = true
                ),
                0
            )?.actionIntent
        )
        val walkOneAction = walkAction("walk-a")
        val walkTwoAction = walkAction("walk-b")

        val recording = builder.build(
            payload = LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = "rec-1",
                title = "Morning Hike",
                runState = LiveUpdateRunState.RECORDING,
                distanceMeters = 500.0,
                actionTarget = LiveUpdateActionTarget.Recording("rec-1")
            ),
            distanceUnit = DistanceUnit.METRIC,
            requestPromoted = true
        )
        val recordingAction = checkNotNull(NotificationCompat.getAction(recording, 0)?.actionIntent)

        assertThat(walkOneAction).isNotEqualTo(walkTwoAction)
        assertThat(NotificationActionDispatch.readTarget(shadowOf(walkOneAction).savedIntent))
            .isEqualTo(LiveUpdateActionTarget.Walk(HikeId("h1"), 1_000L, "walk-a"))
        assertThat(NotificationActionDispatch.readTarget(shadowOf(walkTwoAction).savedIntent))
            .isEqualTo(LiveUpdateActionTarget.Walk(HikeId("h1"), 1_000L, "walk-b"))
        assertThat(NotificationActionDispatch.readTarget(shadowOf(recordingAction).savedIntent))
            .isEqualTo(LiveUpdateActionTarget.Recording("rec-1"))
    }

    @Test
    fun disablingLiveUpdatesOrUnavailablePromotionKeepsRegularOngoingNotificationWithMetrics() {
        controller.onRecordingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = "rec-promo-1",
                title = "Ridge Loop",
                runState = LiveUpdateRunState.RECORDING,
                distanceMeters = 1_250.0,
                elevationGainMeters = 140.0,
                timerStartEpochMillis = clock.now().toEpochMilli()
            )
        )
        val initial = poster.posted.last().second
        assertThat(initial.extras.getBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING)).isTrue()

        controller.onPreferencesChanged(liveUpdatesEnabled = false, distanceUnit = DistanceUnit.METRIC)
        val regularWhenOff = poster.posted.last().second
        assertThat(poster.cancelCount).isEqualTo(0)
        assertThat(regularWhenOff.extras.getBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING)).isFalse()
        assertThat(regularWhenOff.flags and Notification.FLAG_ONGOING_EVENT).isNotEqualTo(0)
        assertThat(regularWhenOff.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).contains("1.2 km")

        poster.canPostPromoted = false
        controller.onPreferencesChanged(liveUpdatesEnabled = true, distanceUnit = DistanceUnit.METRIC)
        val regularWhenUnsupported = poster.posted.last().second
        assertThat(poster.cancelCount).isEqualTo(0)
        assertThat(regularWhenUnsupported.extras.getBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING))
            .isFalse()
        assertThat(regularWhenUnsupported.flags and Notification.FLAG_ONGOING_EVENT).isNotEqualTo(0)
        assertThat(regularWhenUnsupported.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            .contains("1.2 km")
    }

    private class RecordingTestPoster : NotificationPoster {
        val posted = mutableListOf<Pair<Int, Notification>>()
        var shown: Notification? = null
        var cancelCount = 0
        var canPostPromoted: Boolean = true
        var allowsNotifications: Boolean = true
        var beforePost: () -> Unit = {}

        override fun canPostPromotedNotifications(): Boolean = canPostPromoted

        override fun post(notificationId: Int, notification: Notification) {
            beforePost()
            if (!allowsNotifications) return
            posted.add(notificationId to notification)
            shown = notification
        }

        override fun cancel(notificationId: Int) {
            cancelCount += 1
            shown = null
        }

        override fun isShowing(notificationId: Int): Boolean = shown != null
    }

    private companion object {
        val RIDGE_RECORDING =
            LiveUpdatePayload(LiveUpdateKind.RECORDING, "rec", "Ridge", LiveUpdateRunState.RECORDING, 100.0)
        val THUMSEE_WALK = LiveUpdatePayload(
            LiveUpdateKind.FOLLOWING,
            "walk",
            "Thumsee Loop",
            LiveUpdateRunState.FOLLOWING,
            450.0,
            progressPercent = 90,
            actionTarget = LiveUpdateActionTarget.Walk(HikeId("thumsee"), 1_000L, "walk")
        )
    }
}
