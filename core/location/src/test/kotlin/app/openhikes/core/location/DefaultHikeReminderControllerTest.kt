package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import app.openhikes.core.model.HikeReminderPolicy
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class DefaultHikeReminderControllerTest {
    private val startMillis = 1_700_000_000_000L
    private val anchor = GeoCoordinate(47.71842, 12.83177)
    private val hikeId = HikeId("ridge-loop")
    private val trailTitle = "Ridge Loop"
    private val recordingId = "rec-1"

    @Test
    fun pausedRecordingArmsWatchFiltersInvalidFixesAndPostsResumeReminder() = runTest {
        val harness = createHarness()
        try {
            // Pause without anchor is not watched.
            assertThat(harness.controller.recordingDidPause(null, startMillis)).isFalse()
            assertThat(harness.controller.isWatchingPausedRecording).isFalse()

            // Pause with anchor arms watch and checks authorization.
            assertThat(harness.controller.recordingDidPause(anchor, startMillis)).isTrue()
            harness.controller.settle()
            assertThat(harness.controller.isWatchingPausedRecording).isTrue()
            assertThat(harness.notifier.canPostChecks).isEqualTo(1)

            // Loose accuracy (> 200 m), pre-pause cached fix, and small stroll are ignored.
            harness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 900.0, accuracy = 350.0, atMillis = startMillis + 300_000L)
            )
            harness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 800.0, accuracy = 15.0, atMillis = startMillis - 60_000L)
            )
            harness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 100.0, accuracy = 15.0, atMillis = startMillis + 300_000L)
            )
            // Delayed batch (300 m over 20 min) is not a pace burst.
            harness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 300.0, accuracy = 15.0, atMillis = startMillis + 1_500_000L)
            )
            // Out-of-order older fix is dropped.
            harness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 900.0, accuracy = 15.0, atMillis = startMillis + 60_000L)
            )
            harness.controller.settle()
            assertThat(harness.notifier.posted).isEmpty()

            // Moving 700 m away triggers RESUME_RECORDING.
            harness.clock.advanceBy(Duration.ofMinutes(30))
            harness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 700.0, accuracy = 15.0, atMillis = startMillis + 1_800_000L)
            )
            harness.controller.settle()
            assertThat(harness.notifier.postedKinds).containsExactly(HikeReminderKind.RESUME_RECORDING)
            val payload = harness.notifier.postedReminders.single().payload as HikeReminderPayload.ResumeRecording
            assertThat(payload.movedMeters).isWithin(5.0).of(700.0)
            assertThat(payload.pausedForMillis).isEqualTo(30L * 60_000L)

            // Resuming withdraws RESUME_RECORDING and stops watching.
            harness.controller.recordingDidResume()
            harness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 2_500.0, accuracy = 10.0, atMillis = startMillis + 2_400_000L)
            )
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).contains(HikeReminderKind.RESUME_RECORDING)
            assertThat(harness.notifier.postedKinds).containsExactly(HikeReminderKind.RESUME_RECORDING)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun switchOffMidPauseDisarmsWatchAndSweepsOnlyOnOnToOffTransition() = runTest {
        val harness = createHarness()
        try {
            var watchEndedCount = 0
            var offTrailClearedCount = 0
            harness.controller.onPausedRecordingWatchEnded = { watchEndedCount += 1 }
            harness.controller.onOffTrailQuestionChanged = { asked -> if (!asked) offTrailClearedCount += 1 }
            assertThat(harness.controller.recordingDidPause(anchor, startMillis)).isTrue()

            harness.settings.setHikeRemindersEnabled(false)
            // Unrelated setting changes while already OFF must not sweep again.
            harness.settings.setAutoPauseEnabled(false)
            harness.settings.setJunctionWarningsEnabled(true)
            harness.controller.settle()

            assertThat(watchEndedCount).isEqualTo(1)
            assertThat(offTrailClearedCount).isEqualTo(1)
            assertThat(harness.controller.isWatchingPausedRecording).isFalse()
            assertThat(harness.notifier.withdrawn).containsAtLeastElementsIn(HikeReminderKind.entries)
            val withdrawCountAfterFirstSweep = harness.notifier.withdrawn.size
            harness.settings.setAutoPauseEnabled(true)
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).hasSize(withdrawCountAfterFirstSweep)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun switchAlreadyOffAtLaunchDoesNotSweepUntilToggledOnThenOff() = runTest {
        val harness = createHarness(remindersEnabled = false)
        try {
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).isEmpty()
            assertThat(harness.controller.recordingDidPause(anchor, startMillis)).isFalse()

            harness.settings.setHikeRemindersEnabled(true)
            harness.settings.setHikeRemindersEnabled(false)
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).containsAtLeastElementsIn(HikeReminderKind.entries)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun delayedInitialOffSettingDisarmsWatchesArmedBeforeFirstEmission() = runTest {
        val clock = TestClock(Instant.ofEpochMilli(startMillis))
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val notifier = LocalFakeHikeReminderNotifier()
        val gatedFlow = MutableSharedFlow<UserSettings>(replay = 0)
        val controller = DefaultHikeReminderController(
            notifier = notifier,
            userSettingsRepository = LocalGatedUserSettingsRepository(gatedFlow),
            clock = HikeClock(clock),
            applicationScope = scope
        )
        try {
            var recordingWatchEnded = 0
            var walkWatchEnded = 0
            var offTrailCleared = 0
            controller.onPausedRecordingWatchEnded = { recordingWatchEnded += 1 }
            controller.onPausedWalkWatchEnded = { walkWatchEnded += 1 }
            controller.onOffTrailQuestionChanged = { asked -> if (!asked) offTrailCleared += 1 }

            assertThat(controller.recordingDidPause(anchor, startMillis)).isTrue()
            controller.walkDidPause(hikeId, trailTitle, anchorDistanceMeters = 200.0, pausedAtEpochMillis = startMillis)
            assertThat(controller.isWatchingPausedRecording).isTrue()
            assertThat(controller.isWatchingPausedWalk).isTrue()

            gatedFlow.emit(UserSettings(hikeRemindersEnabled = false))
            controller.settle()

            assertThat(controller.isWatchingPausedRecording).isFalse()
            assertThat(controller.isWatchingPausedWalk).isFalse()
            assertThat(recordingWatchEnded).isEqualTo(1)
            assertThat(walkWatchEnded).isEqualTo(1)
            assertThat(offTrailCleared).isEqualTo(1)
            assertThat(notifier.withdrawn).containsAtLeastElementsIn(HikeReminderKind.entries)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun permissionRefusalStopsPausedWatchAndRefusedPostRetriesOnForeground() = runTest {
        val deniedHarness = createHarness(authorized = false)
        try {
            var watchEnded = 0
            deniedHarness.controller.onPausedRecordingWatchEnded = { watchEnded += 1 }
            deniedHarness.controller.recordingDidPause(anchor, startMillis)
            deniedHarness.controller.settle()
            assertThat(watchEnded).isEqualTo(1)
            assertThat(deniedHarness.controller.isWatchingPausedRecording).isFalse()
        } finally {
            deniedHarness.scope.cancel()
        }

        val retryHarness = createHarness(authorized = true)
        try {
            retryHarness.controller.recordingDidPause(anchor, startMillis)
            retryHarness.controller.settle()

            retryHarness.notifier.refuseNextPosts = 1
            retryHarness.clock.advanceBy(Duration.ofMinutes(10))
            retryHarness.controller.recordingObserved(
                fixNorthOfAnchor(meters = 650.0, accuracy = 10.0, atMillis = startMillis + 600_000L)
            )
            retryHarness.controller.settle()
            assertThat(retryHarness.notifier.refusedPosts).isEqualTo(1)
            assertThat(retryHarness.notifier.posted).isEmpty()

            // Returning to foreground retries the refunded owed resume reminder immediately.
            retryHarness.controller.onAppForegrounded()
            retryHarness.controller.settle()
            assertThat(retryHarness.notifier.postedKinds).containsExactly(HikeReminderKind.RESUME_RECORDING)
        } finally {
            retryHarness.scope.cancel()
        }
    }

    @Test
    fun runningStillnessPostsPauseSuggestionWithdrawsOnMovementAndRetriesAfterRefusal() = runTest {
        val harness = createHarness()
        try {
            harness.notifier.refuseNextPosts = 1
            harness.controller.recordingObservedStillness(isStationary = true, atEpochMillis = startMillis)
            harness.controller.recordingObservedStillness(
                isStationary = true,
                atEpochMillis = startMillis + HikeReminderPolicy.STILL_FOR_MILLIS
            )
            harness.controller.settle()
            assertThat(harness.notifier.refusedPosts).isEqualTo(1)
            assertThat(harness.notifier.posted).isEmpty()

            harness.controller.onAppForegrounded()
            harness.controller.settle()
            assertThat(harness.notifier.postedKinds).containsExactly(HikeReminderKind.PAUSE_RECORDING)

            harness.controller.recordingObservedStillness(
                isStationary = false,
                atEpochMillis = startMillis + HikeReminderPolicy.STILL_FOR_MILLIS + 60_000L
            )
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).contains(HikeReminderKind.PAUSE_RECORDING)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun longAutoPauseSetsTheAlarmForHalfAnHourAfterTheStopAndTakesItBack() = runTest {
        val harness = createHarness()
        try {
            val stoppedAt = startMillis - 5L * 60_000L
            harness.controller.recordingDidAutoPause(stoppedAt)
            harness.controller.settle()
            assertThat(harness.alarm.waiting)
                .isEqualTo(
                    LocalFakeAutoPauseReminderAlarm.WakeUp(
                        pause = RecordingAutoPause(recordingId, stoppedAt),
                        atElapsedMillis = harness.clock.monotonicMillis() + 25L * 60_000L
                    )
                )
            assertThat(harness.notifier.posted).isEmpty()

            harness.controller.recordingAutoPauseDidEnd()
            harness.controller.settle()
            assertThat(harness.alarm.waiting).isNull()
            assertThat(harness.notifier.withdrawn).contains(HikeReminderKind.LONG_AUTO_PAUSE)

            // Ended while Android is still asked whether a notification may show.
            val gate = CompletableDeferred<Unit>()
            harness.notifier.canPostGate = gate
            harness.controller.recordingDidAutoPause(stoppedAt)
            harness.controller.recordingAutoPauseDidEnd()
            gate.complete(Unit)
            harness.notifier.canPostGate = null
            harness.controller.settle()
            assertThat(harness.alarm.waiting).isNull()

            // Switching the reminders off takes it back too.
            harness.controller.recordingDidAutoPause(stoppedAt)
            harness.controller.settle()
            assertThat(harness.alarm.waiting).isNotNull()
            harness.settings.setHikeRemindersEnabled(false)
            harness.controller.settle()
            assertThat(harness.alarm.waiting).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun anAutoPauseNoticedLateIsRemindedOfAtOnceAndARefusedReminderIsNotRetried() = runTest {
        val harness = createHarness()
        try {
            val stoppedAt = startMillis - 40L * 60_000L
            harness.controller.recordingDidAutoPause(stoppedAt)
            harness.controller.settle()
            assertThat(harness.notifier.postedReminders.single().payload)
                .isEqualTo(HikeReminderPayload.LongAutoPause(pausedForMillis = 40L * 60_000L))
            assertThat(harness.alarm.waiting).isNull()

            harness.notifier.refuseNextPosts = 1
            harness.controller.recordingDidAutoPause(stoppedAt)
            harness.controller.settle()
            harness.controller.onAppForegrounded()
            harness.controller.settle()
            assertThat(harness.notifier.postedReminders).hasSize(1)

            // Without notifications the phone is not woken for one.
            harness.notifier.isAuthorized = false
            harness.controller.recordingDidAutoPause(startMillis)
            harness.controller.settle()
            assertThat(harness.alarm.waiting).isNull()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun theAlarmRemindsOnlyOfThePauseThatGoesOnHere() = runTest {
        val harness = createHarness()
        try {
            val pause = RecordingAutoPause(recordingId, startMillis)
            val notAsked: suspend () -> Long? = { error("This process knows, so the disk is not asked") }
            harness.controller.recordingDidAutoPause(startMillis)
            harness.clock.advanceBy(Duration.ofMinutes(47))

            harness.controller.autoPauseReminderIsDue(pause.copy(sessionId = "another"), notAsked)
            harness.controller.autoPauseReminderIsDue(pause.copy(stoppedAtEpochMillis = startMillis - 1L), notAsked)
            assertThat(harness.notifier.posted).isEmpty()

            // Ended while Android is still asked whether a notification may show.
            val gate = CompletableDeferred<Unit>()
            harness.notifier.canPostGate = gate
            val ringing = launch(start = CoroutineStart.UNDISPATCHED) {
                harness.controller.autoPauseReminderIsDue(pause, notAsked)
            }
            harness.controller.recordingAutoPauseDidEnd()
            gate.complete(Unit)
            harness.notifier.canPostGate = null
            ringing.join()
            harness.controller.settle()
            assertThat(harness.notifier.posted).isEmpty()

            harness.controller.recordingDidAutoPause(startMillis)
            harness.controller.settle()
            val shown = harness.notifier.postedReminders.single()
            assertThat(shown.payload).isEqualTo(HikeReminderPayload.LongAutoPause(47L * 60_000L))
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun beforeThisProcessKnowsOfARecordingTheDiskSaysWhetherThePauseGoesOn() = runTest {
        val pause = RecordingAutoPause(recordingId, startMillis)
        val lasted = 33L * 60_000L

        val reminded = createHarness()
        reminded.controller.autoPauseReminderIsDue(pause) { null }
        assertThat(reminded.notifier.posted).isEmpty()
        reminded.controller.autoPauseReminderIsDue(pause) { lasted }
        assertThat(reminded.notifier.postedReminders.single().payload)
            .isEqualTo(HikeReminderPayload.LongAutoPause(lasted, isUsingLocation = false))
        reminded.scope.cancel()

        val broughtBack = createHarness()
        broughtBack.controller.autoPauseReminderIsDue(pause) {
            // The hiker opens the app while the disk is read.
            broughtBack.controller.recordingAutoPauseDidEnd()
            lasted
        }
        assertThat(broughtBack.notifier.posted).isEmpty()
        broughtBack.scope.cancel()

        val switchedOff = createHarness(remindersEnabled = false)
        switchedOff.controller.autoPauseReminderIsDue(pause) { lasted }
        assertThat(switchedOff.notifier.posted).isEmpty()
        switchedOff.scope.cancel()

        val notAllowed = createHarness(authorized = false)
        notAllowed.controller.autoPauseReminderIsDue(pause) { lasted }
        assertThat(notAllowed.notifier.posted).isEmpty()
        notAllowed.scope.cancel()
    }

    @Test
    fun pausedWalkRemindsInEitherDirectionAndIsSuppressedByActiveRecording() = runTest {
        val harness = createHarness()
        try {
            var recordingActive = false
            harness.controller.hasActiveRecording = { recordingActive }
            val pausedAt = startMillis + 600_000L
            harness.controller.walkDidPause(
                hikeId,
                trailTitle,
                anchorDistanceMeters = 2_000.0,
                pausedAtEpochMillis = pausedAt
            )

            // Pre-pause fix is ignored.
            harness.controller.walkObservedPausedProgress(distanceAlongRouteMeters = 500.0, atEpochMillis = startMillis)
            harness.controller.settle()
            assertThat(harness.notifier.posted).isEmpty()

            // Active recording suppresses walk reminder.
            recordingActive = true
            harness.controller.walkObservedPausedProgress(
                distanceAlongRouteMeters = 1_200.0,
                atEpochMillis = pausedAt + 300_000L
            )
            harness.controller.settle()
            assertThat(harness.notifier.posted).isEmpty()

            // Once recording stops, walking backwards 600 m triggers RESUME_WALK.
            recordingActive = false
            harness.controller.walkObservedPausedProgress(
                distanceAlongRouteMeters = 1_400.0,
                atEpochMillis = pausedAt + 600_000L
            )
            harness.controller.settle()
            assertThat(harness.notifier.postedKinds).containsExactly(HikeReminderKind.RESUME_WALK)
            val payload = harness.notifier.postedReminders.single().payload as HikeReminderPayload.ResumeWalk
            assertThat(payload.trailTitle).isEqualTo(trailTitle)
            assertThat(payload.movedMeters).isWithin(0.01).of(600.0)

            harness.controller.walkDidResumeOrEnd()
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).contains(HikeReminderKind.RESUME_WALK)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun offTrailFiresInAppQuestionEvenWhenNotificationsDeniedAndPostsBannerOnceAuthorized() = runTest {
        val harness = createHarness(authorized = false)
        try {
            val questionEvents = ArrayList<Boolean>()
            harness.controller.onOffTrailQuestionChanged = { questionEvents.add(it) }

            // Unmatched null fix does nothing.
            harness.controller.walkObservedOffTrail(null, hikeId, trailTitle, startMillis)
            harness.controller.walkObservedOffTrail(300.0, hikeId, trailTitle, startMillis)
            harness.controller.walkObservedOffTrail(
                320.0,
                hikeId,
                trailTitle,
                startMillis + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS
            )
            harness.controller.settle()

            assertThat(questionEvents).containsExactly(true)
            assertThat(harness.notifier.posted).isEmpty()

            // User enables notification permission in Settings and returns to foreground -> banner posts.
            harness.notifier.isAuthorized = true
            harness.controller.onAppForegrounded()
            harness.controller.settle()
            assertThat(harness.notifier.postedKinds).containsExactly(HikeReminderKind.LEFT_THE_TRAIL)

            // Rejoining withdraws banner and clears in-app question.
            harness.controller.walkObservedOffTrail(
                20.0,
                hikeId,
                trailTitle,
                startMillis + HikeReminderPolicy.OFF_TRAIL_DWELL_MILLIS * 2
            )
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).contains(HikeReminderKind.LEFT_THE_TRAIL)
            assertThat(questionEvents).containsExactly(true, false).inOrder()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun afterDarkPostsOnceRespectsRecordingPrecedenceAndExpiresAtDusk() = runTest {
        val harness = createHarness()
        try {
            val dusk = startMillis + 2L * 3_600_000L
            var recordingActive = true
            harness.controller.hasActiveRecording = { recordingActive }

            // Active recording suppresses AFTER_DARK.
            harness.controller.walkFinishEstimated(
                finishAtEpochMillis = dusk + 20L * 60_000L,
                civilDuskEpochMillis = dusk,
                hikeId = hikeId,
                trailTitle = trailTitle,
                atEpochMillis = startMillis,
                timeZoneId = "Europe/Berlin"
            )
            harness.controller.settle()
            assertThat(harness.notifier.posted).isEmpty()

            // Without recording, posts once per walk.
            recordingActive = false
            harness.controller.walkFinishEstimated(
                finishAtEpochMillis = dusk + 20L * 60_000L,
                civilDuskEpochMillis = dusk,
                hikeId = hikeId,
                trailTitle = trailTitle,
                atEpochMillis = startMillis,
                timeZoneId = "Europe/Berlin"
            )
            harness.controller.walkFinishEstimated(
                finishAtEpochMillis = dusk + 35L * 60_000L,
                civilDuskEpochMillis = dusk,
                hikeId = hikeId,
                trailTitle = trailTitle,
                atEpochMillis = startMillis + 60_000L,
                timeZoneId = "Europe/Berlin"
            )
            harness.controller.settle()
            assertThat(harness.notifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
            assertThat(harness.notifier.posted.single().timeZoneId).isEqualTo("Europe/Berlin")

            // Stop following withdraws and re-arms; held-back proposal expires once dusk arrives.
            harness.controller.walkDidStopFollowing()
            harness.notifier.isAuthorized = false
            harness.controller.walkFinishEstimated(
                finishAtEpochMillis = dusk + 20L * 60_000L,
                civilDuskEpochMillis = dusk,
                hikeId = hikeId,
                trailTitle = trailTitle,
                atEpochMillis = startMillis + 120_000L,
                timeZoneId = "Europe/Berlin"
            )
            harness.controller.settle()
            assertThat(harness.notifier.withdrawn).contains(HikeReminderKind.AFTER_DARK)

            harness.clock.advanceBy(Duration.ofHours(2))
            harness.notifier.isAuthorized = true
            harness.controller.onAppForegrounded()
            harness.controller.settle()
            assertThat(harness.notifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
        } finally {
            harness.scope.cancel()
        }
    }

    private fun TestScope.createHarness(remindersEnabled: Boolean = true, authorized: Boolean = true): Harness {
        val clock = TestClock(Instant.ofEpochMilli(startMillis))
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val notifier = LocalFakeHikeReminderNotifier(isAuthorized = authorized)
        val settings = LocalFakeUserSettingsRepository(UserSettings(hikeRemindersEnabled = remindersEnabled))
        val alarm = LocalFakeAutoPauseReminderAlarm()
        val controller = DefaultHikeReminderController(
            notifier = notifier,
            userSettingsRepository = settings,
            clock = HikeClock(clock),
            applicationScope = scope,
            autoPauseAlarm = alarm
        )
        controller.activeRecordingId = { recordingId }
        return Harness(clock, scope, notifier, alarm, settings, controller)
    }

    private fun fixNorthOfAnchor(meters: Double, accuracy: Double, atMillis: Long): LocationFix {
        val latDelta = meters / 111_111.0
        return LocationFix(
            latitude = anchor.latitude + latDelta,
            longitude = anchor.longitude,
            timestampEpochMillis = atMillis,
            horizontalAccuracyMeters = accuracy
        )
    }

    private data class Harness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val notifier: LocalFakeHikeReminderNotifier,
        val alarm: LocalFakeAutoPauseReminderAlarm,
        val settings: LocalFakeUserSettingsRepository,
        val controller: DefaultHikeReminderController
    )
}
