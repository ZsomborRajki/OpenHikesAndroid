package app.openhikes.core.location

import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.ArrivalConfirmation
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a background fix starts, how an arrival ends, and when it becomes a walk. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
internal class BackgroundTrailArrivalTest : BackgroundTrailFixture() {
    @Test
    fun arrivingStartsNoWalkOnlyTheServiceSayingTheHikerIsNearTheTrail() = runTest {
        val (controller, tracker) = createArmedTracker()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3], speedMps = null, accuracyMeters = 80.0))

        val session = controller.sessionState.value
        assertThat(session.isWalkActive).isFalse()
        assertThat(session.arrivingTrail?.hikeId).isEqualTo(hike.id)
        assertThat(session.arrivingTrail?.title).isEqualTo(hike.displayTitle)
        assertThat(session.arrivingTrail?.arrivalId).isNotEmpty()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(locationFeed.activeProfile.value?.copy(endsAtElapsedMillis = null))
            .isEqualTo(RecordingEnergyProfile.Precise)
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        // The arming stays, watching, but this arrival is spent until the hiker is seen away again.
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
        assertThat(store.stored?.seenAway).isFalse()
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun aServiceReplyAfterRevocationNeverRegistersGpsEvenIfNotificationsAreBack() = runTest {
        val (controller, tracker) = createArmedTracker()
        val reply = CompletableDeferred<Unit>()
        serviceBridge.onEnsureStarted = { reply.await() }
        val requests = mutableListOf<RecordingEnergyProfile>()
        locationFeed.startRegistrationResult = {
            requests.add(it)
            LocationRegistrationResult.Registered
        }
        val arrival = async { controller.confirmArrival(hike) }
        testScheduler.runCurrent()
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)

        allowances.allowances = allowances.allowances.copy(notifications = false)
        tracker.refreshAccess()
        testScheduler.runCurrent()
        allowances.allowances = allowances.allowances.copy(notifications = true)
        reply.complete(Unit)

        assertThat(arrival.await()).isEqualTo(TrailArrivalStart.NOT_STARTED)
        assertThat(requests).isEmpty()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(giveUpAlarm.scheduledAt).isNull()
    }

    @Test
    fun losingNotificationsEndsTheCheckButLeavesStartingByHandAvailable() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()

        allowances.allowances = allowances.allowances.copy(notifications = false)
        tracker.refreshAccess()
        testScheduler.runCurrent()

        assertThat(watch.isWatching).isFalse()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(giveUpAlarm.scheduledAt).isNull()
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()

        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.sessionState.value.isFollowing).isTrue()
    }

    @Test
    fun aBackgroundDeliveryCanDiscoverTheLossWhileTheAppStaysClosed() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        allowances.allowances = allowances.allowances.copy(notifications = false)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[4]))

        assertThat(watch.isWatching).isFalse()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun aConfirmingFixAheadOfTheAccessRefreshCannotStartAnInvisibleWalk() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        allowances.allowances = allowances.allowances.copy(notifications = false)

        walkAlong(300.0, 400.0, 500.0, 600.0)

        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
    }

    @Test
    fun losingNotificationsDuringTheFirstCheckpointTakesTheStartBack() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val writing = CompletableDeferred<Unit>()
        hikeRepository.nextPersistGate = writing
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.nextPersistGate).isNull()

        hikeRepository.refusesEndings = true
        allowances.allowances = allowances.allowances.copy(notifications = false)
        tracker.refreshAccess()
        writing.complete(Unit)
        testScheduler.runCurrent()

        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(hikeRepository.savedWalks()).isEmpty()

        val (restarted, _) = createTracker()
        restarted.restoreAtLaunch()
        assertThat(restarted.sessionState.value.isWalkActive).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
    }

    @Test
    fun restoringNotificationsDuringTheWriteCannotReviveTheOldArrivalButANewArrivalCanStart() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        val writing = CompletableDeferred<Unit>()
        hikeRepository.nextPersistGate = writing
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(hikeRepository.nextPersistGate).isNull()

        allowances.allowances = allowances.allowances.copy(notifications = false)
        tracker.refreshAccess()
        testScheduler.runCurrent()
        allowances.allowances = allowances.allowances.copy(notifications = true)
        writing.complete(Unit)
        testScheduler.runCurrent()

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()

        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL))
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isFollowing).isTrue()

        val (restarted, _) = createTracker()
        restarted.restoreAtLaunch()
        assertThat(restarted.sessionState.value.isFollowing).isTrue()
        assertThat(restarted.sessionState.value.activeWalkKey).isEqualTo(controller.sessionState.value.activeWalkKey)
    }

    @Test
    fun settingOffAlongTheTrailStartsTheWalkInTheServiceAlreadyRunning() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        walkAlong(300.0, 400.0, 500.0, 600.0)

        val session = controller.sessionState.value
        assertThat(session.walkedHikeId).isEqualTo(hike.id)
        assertThat(session.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(session.arrivingTrail).isNull()
        assertThat(session.startNotice?.hikeId).isEqualTo(hike.id)
        // Android is not asked a second time from the background: the walk took over the arrival's service.
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(serviceBridge.stopServiceCount).isEqualTo(0)
        assertThat(tracker.arming.value.armed).isNull()
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()

        // Ended like any walk, it is kept as one: History reads it from the library's walks.
        walkAlong(700.0, 800.0)
        controller.endWalk(null)
        assertThat(hikeRepository.savedWalks().map { it.hikeId }).containsExactly(hike.id)
    }

    @Test
    fun widgetMapsStayLocalFromArrivalThroughTheFinalRedrawUntilTheAppOpens() = runTest {
        val (controller, tracker) = createArmedTracker()
        assertThat(controller.keepsWidgetMapsOnPhone()).isTrue()
        controller.onAppForegrounded()
        controller.onAppBackgrounded()
        assertThat(controller.keepsWidgetMapsOnPhone()).isFalse()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()
        assertThat(controller.keepsWidgetMapsOnPhone()).isTrue()
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(controller.keepsWidgetMapsOnPhone()).isTrue()
        controller.endWalk(null)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.keepsWidgetMapsOnPhone()).isTrue()
        controller.onAppForegrounded()
        assertThat(controller.keepsWidgetMapsOnPhone()).isFalse()
    }

    @Test
    fun aClockPutRightWhileTheHikerSetsOffStillStartsTheWalk() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        walkAlong(300.0, 400.0)

        clock.set(clock.now().minus(Duration.ofHours(1)))
        walkAlong(500.0, 600.0)

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aFalseArrivalGivesUpAfterTheTimeLimitAndLeavesNothingBehind() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        // Standing at the car park: fixes, but no step along the trail.
        walkAlong(300.0, 310.0, 295.0)

        testScheduler.advanceTimeBy(ArrivalConfirmation.GIVE_UP_AFTER_MILLIS + 1L)

        val session = controller.sessionState.value
        assertThat(session.arrivingTrail).isNull()
        assertThat(session.isWalkActive).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        // Detected and never followed: nothing for History to show.
        assertThat(hikeRepository.savedWalks()).isEmpty()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun drivingPastTheTrailEndsTheConfirmationAsSoonAsGpsSeesTheHikerAway() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3], speedMps = null, accuracyMeters = 80.0))
        assertThat(controller.sessionState.value.arrivingTrail).isNotNull()

        // The next GPS fix is down the road, kilometers from the line.
        clock.advanceBy(Duration.ofSeconds(30))
        locationFeed.emitFix(
            LocationFix(
                latitude = FAR_FROM_TRAIL.latitude,
                longitude = FAR_FROM_TRAIL.longitude,
                timestampEpochMillis = clock.now().toEpochMilli() - 1_000L,
                horizontalAccuracyMeters = 8.0,
                speedMps = 22.0
            )
        )
        testScheduler.runCurrent()

        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun notNowEndsTheConfirmationAtOnceAndKeepsTheTrailArmed() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        controller.dismissArrival()

        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(giveUpAlarm.scheduledAt).isNull()
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun followTurnedOffSinceTheHikeWasReadStopsAClosedAppArrival() = runTest {
        val (controller, _) = createArmedTracker()
        // The hiker turned Follow off; the arrival still holds the copy read before.
        assertThat(controller.setAutoFollowEnabled(hike.id, false)).isTrue()

        val start = controller.confirmArrival(hike)

        assertThat(start).isEqualTo(TrailArrivalStart.NOT_STARTED)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
    }

    @Test
    fun followTurnedOnOnlyByTheHikeScreenLetsAStaleOffCopyArrive() = runTest {
        val followOff = hike.copy(autoFollowEnabled = false)
        hikeRepository.replaceHikes(listOf(followOff))
        val (controller, _) = createTracker()

        // Stored off and nothing chosen since: no arrival.
        assertThat(controller.confirmArrival(followOff)).isEqualTo(TrailArrivalStart.NOT_STARTED)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)

        // The hike screen turned it on: the older copy no longer decides.
        assertThat(controller.setAutoFollowEnabled(hike.id, true)).isTrue()
        assertThat(controller.confirmArrival(followOff)).isEqualTo(TrailArrivalStart.CONFIRMING)
        assertThat(controller.sessionState.value.arrivingTrail?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun aPhoneThatSleptThroughTheTimeLimitGivesUpWhenItsAlarmWakesIt() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(giveUpAlarm.scheduledAt)
            .isEqualTo(clock.monotonicMillis() + ArrivalConfirmation.GIVE_UP_AFTER_MILLIS)
        // The platform ends the GPS itself then, however late the inexact alarm rings.
        assertThat(locationFeed.activeProfile.value?.endsAtElapsedMillis).isEqualTo(giveUpAlarm.scheduledAt)

        // Indoors with the screen off: no fix, and the timer counts no time while the phone sleeps.
        clock.advanceBy(Duration.ofMinutes(5))
        controller.giveUpArrivalIfDue()
        assertThat(controller.sessionState.value.arrivingTrail).isNotNull()

        clock.advanceBy(Duration.ofMinutes(11))
        controller.giveUpArrivalIfDue()

        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(serviceBridge.stopServiceCount).isEqualTo(1)
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(giveUpAlarm.scheduledAt).isNull()
    }

    @Test
    fun aHikerParkedBesideTheTrailSetsOffOneConfirmationUntilTheyLeave() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        testScheduler.advanceTimeBy(ArrivalConfirmation.GIVE_UP_AFTER_MILLIS + 1L)

        // Still parked there: one delivery after another at the line.
        repeat(3) {
            clock.advanceBy(Duration.ofMinutes(20))
            tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        }
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(controller.sessionState.value.arrivingTrail).isNull()

        // They drive away and come back another day: that is a new arrival.
        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL))
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(2)
        assertThat(controller.sessionState.value.arrivingTrail?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun aTrailheadBesideHomeArmedAtHomeIsNoArrival() = runTest {
        // Armed in the app at home, within the fence, and no fix has seen the hiker anywhere else.
        val (controller, tracker) = createTracker()
        controller.attachForegroundHike(hike, profile)
        controller.detachForegroundHike(hike.id)

        repeat(3) {
            clock.advanceBy(Duration.ofMinutes(20))
            tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[0], speedMps = null, accuracyMeters = 40.0))
        }

        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun theHikeARecordingJustSavedIsNotFollowedFromWhereTheHikerStands() = runTest {
        // Saving a recording opens the saved hike's screen, which arms it; the hiker is standing on its line.
        val recorded = hike.copy(id = HikeId("just-recorded"))
        hikeRepository.replaceHikes(listOf(hike, recorded))
        val (controller, tracker) = createTracker()
        controller.attachForegroundHike(recorded, profile)
        controller.detachForegroundHike(recorded.id)
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(recorded.id)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS.last(), speedMps = null, accuracyMeters = 30.0))

        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
    }

    @Test
    fun aWalkedTrailReopenedAtTheCarParkAfterTheProcessEndedIsNoArrival() = runTest {
        val (firstController, _) = createArmedTracker()
        firstController.attachForegroundHike(hike, profile)
        assertThat(firstController.startByHand(hike.id)).isTrue()
        firstController.endWalk(null)
        // The process ends; a new one starts, and the hiker reopens the trail at the car park.
        val startsBefore = serviceBridge.ensureStartedCount
        val (controller, tracker) = createTracker()
        controller.attachForegroundHike(hike, profile)
        controller.detachForegroundHike(hike.id)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[0], speedMps = null, accuracyMeters = 80.0))

        assertThat(serviceBridge.ensureStartedCount).isEqualTo(startsBefore)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
    }

    @Test
    fun arrivalAndWalkActionIdentitiesRemainDistinctAcrossProcessRecreation() = runTest {
        val (firstProcess, _) = createTracker()
        assertThat(firstProcess.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        val firstArrival = checkNotNull(firstProcess.sessionState.value.arrivingTrail)

        // Process recreation: a new controller starts a fresh arrival on the same trail.
        val (secondProcess, _) = createTracker()
        assertThat(secondProcess.confirmArrival(hike)).isEqualTo(TrailArrivalStart.CONFIRMING)
        val secondArrival = checkNotNull(secondProcess.sessionState.value.arrivingTrail)
        assertThat(secondArrival.arrivalId).isNotEqualTo(firstArrival.arrivalId)

        assertThat(secondProcess.dismissArrival(firstArrival.hikeId, firstArrival.arrivalId)).isFalse()
        assertThat(secondProcess.sessionState.value.arrivingTrail).isEqualTo(secondArrival)

        assertThat(secondProcess.dismissArrival(secondArrival.hikeId, secondArrival.arrivalId)).isTrue()
        assertThat(secondProcess.sessionState.value.arrivingTrail).isNull()

        // Persisted walk restored after process recreation keeps its walk key; a newer walk does not match it.
        firstProcess.dismissArrival()
        firstProcess.attachForegroundHike(hike, profile)
        assertThat(firstProcess.startByHand(hike.id)).isTrue()
        val firstWalkKey = checkNotNull(firstProcess.sessionState.value.activeWalkKey)

        val (restoredProcess, _) = createTracker()
        restoredProcess.restoreAtLaunch()
        assertThat(restoredProcess.pause(firstWalkKey)).isEqualTo(TrailWalkPhaseChange.CHANGED)
        assertThat(restoredProcess.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)

        restoredProcess.endWalk()
        clock.advanceBy(Duration.ofMinutes(1))
        restoredProcess.attachForegroundHike(hike, profile)
        assertThat(restoredProcess.startByHand(hike.id)).isTrue()
        assertThat(restoredProcess.pause(firstWalkKey)).isEqualTo(TrailWalkPhaseChange.STALE)
        assertThat(restoredProcess.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aFixAwayFromTheTrailKeepsWatching() = runTest {
        val (controller, tracker) = createArmedTracker()

        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun arrivingTwiceSetsOffOneConfirmation() = runTest {
        val (controller, tracker) = createArmedTracker()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        clock.advanceBy(Duration.ofMinutes(1))
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[4]))

        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(controller.sessionState.value.arrivingTrail?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun arrivingWhileARecordingRunsStartsNothingAndStandsDown() = runTest {
        val (controller, tracker) = createArmedTracker()
        recordingController.start()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aRecordingStartedWhileWaitingForTheHikerToSetOffEndsTheWait() = runTest {
        val (controller, tracker) = createArmedTracker()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        recordingController.start()

        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun aWalkStartedOnArrivalReadsItsJunctionsOnlyFromThePhoneUntilTheAppIsOpened() = runTest {
        settings = LocalFakeUserSettingsRepository(
            UserSettings(backgroundTrailTrackingEnabled = true, junctionWarningsEnabled = true)
        )
        var networkReads = 0
        val graphs = FakeTrailGraphProvider(
            graph = TrailGraph.Empty,
            assembledOverride = {
                // Any read that may reach the network.
                networkReads += 1
                AssembledTrailGraph(graph = null, isComplete = false)
            }
        )
        val (controller, tracker) = createArmedTracker(
            junctionProvider = DefaultTrailJunctionProvider(
                graphProvider = graphs,
                offlineArchives = NoOfflineArchives,
                defaultDispatcher = UnconfinedTestDispatcher(testScheduler)
            )
        )
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(graphs.cachedGraphOnlyCalls).isEqualTo(1)
        assertThat(networkReads).isEqualTo(0)

        controller.onAppForegrounded()
        assertThat(networkReads).isEqualTo(1)
    }

    private object NoOfflineArchives : OfflineTileArchiveSource {
        override val archiveRevision: StateFlow<Long> = MutableStateFlow(0L)
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(0)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(0)
        override fun readBasemapTile(address: TileAddress): ByteArray? = null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = false
    }
}
