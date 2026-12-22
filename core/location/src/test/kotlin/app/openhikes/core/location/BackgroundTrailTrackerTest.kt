package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.model.ArmedTrail
import app.openhikes.core.model.ArrivalConfirmation
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.BackgroundAllowances
import app.openhikes.core.model.BackgroundLocationAccess
import app.openhikes.core.model.BackgroundTrailTrackingStatus
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TileAddress
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherAlertSession
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeArmedTrailStore
import app.openhikes.core.testing.FakeBackgroundAllowancesSource
import app.openhikes.core.testing.FakeBackgroundLocationAccessSource
import app.openhikes.core.testing.FakeTrailArrivalWatch
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * *Background Trail Tracking* end to end on the JVM: the trail a screen opened is armed, stored,
 * and watched for; a fix delivered while the app is closed starts, in the real walk engine's
 * foreground service, a confirmation that the hiker sets off, which GPS fixes then turn into a
 * walk or which gives up, or stands down, as [app.openhikes.core.model.TrailArrivalDecision] and
 * [ArrivalConfirmation] say. No real location, clock, network, or notification is touched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BackgroundTrailTrackerTest {
    private lateinit var clock: TestClock

    /** The process's own, which stamps every fix; a new one with each [createTracker]. */
    private lateinit var hikeClock: HikeClock
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var settings: LocalFakeUserSettingsRepository
    private lateinit var recordingController: LocalFakeRecordingController
    private lateinit var serviceBridge: LocalFakeServiceBridge
    private lateinit var store: FakeArmedTrailStore
    private lateinit var watch: FakeTrailArrivalWatch
    private lateinit var access: FakeBackgroundLocationAccessSource
    private lateinit var allowances: FakeBackgroundAllowancesSource
    private lateinit var notifier: RecordingArrivalNotifier
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var giveUpAlarm: RecordingGiveUpAlarm
    private val weather = LocalFakeWeatherRepository()

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val track = (GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success).value.first()
        hike = Hike(
            id = HikeId("thumsee-1"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
        profile = RouteProfile.from(hike.route)
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        settings = LocalFakeUserSettingsRepository(UserSettings(backgroundTrailTrackingEnabled = true))
        recordingController = LocalFakeRecordingController()
        serviceBridge = LocalFakeServiceBridge()
        store = FakeArmedTrailStore()
        watch = FakeTrailArrivalWatch()
        access = FakeBackgroundLocationAccessSource(BackgroundLocationAccess.ALL_THE_TIME)
        allowances = FakeBackgroundAllowancesSource()
        notifier = RecordingArrivalNotifier()
        locationFeed = LocalFakeLocationFeed()
        giveUpAlarm = RecordingGiveUpAlarm()
    }

    @Test
    fun withTheSwitchOffOpeningATrailArmsAndWatchesNothing() = runTest {
        settings.setBackgroundTrailTrackingEnabled(false)
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.OFF)
        assertThat(store.stored).isNull()
        assertThat(watch.watchCount).isEqualTo(0)
    }

    @Test
    fun openingATrailArmsItStoresItAndWatchesForIt() = runTest {
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)
        controller.detachForegroundHike(hike.id)

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)
        assertThat(store.stored?.title).isEqualTo(hike.displayTitle)
        assertThat(store.stored?.seenAway).isFalse()
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun aFixAwayFromTheTrailIsRememberedAsAwayAndKeepsWatching() = runTest {
        val (controller, tracker) = createTracker()
        controller.attachForegroundHike(hike, profile)

        tracker.onBackgroundFix(fixAt(FAR_FROM_TRAIL, speedMps = null, accuracyMeters = 900.0))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(store.stored?.seenAway).isTrue()
        assertThat(watch.isWatching).isTrue()
    }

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
    fun locationAllTheTimeDeclinedWatchesNothingAndSaysWhy() = runTest {
        access.access = BackgroundLocationAccess.WHILE_IN_USE
        val (controller, tracker) = createTracker()

        controller.attachForegroundHike(hike, profile)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_LOCATION_ALL_THE_TIME)
        assertThat(watch.watchCount).isEqualTo(0)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun withNotificationsOffNothingIsWatchedAndADeliveryStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()

        allowances.allowances = BackgroundAllowances(notifications = false, batteryUnrestricted = true)
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_NOTIFICATIONS)
        assertThat(watch.isWatching).isFalse()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.arrivingTrail).isNull()

        allowances.allowances = BackgroundAllowances.ALL
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun withBatteryUseRestrictedSettingsDoesNotClaimToBeWatching() = runTest {
        allowances.allowances = BackgroundAllowances(notifications = true, batteryUnrestricted = false)
        val (_, tracker) = createArmedTracker()

        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.BATTERY_RESTRICTED)
    }

    @Test
    fun accessLoweredLaterStopsWatchingAndGivingItBackWatchesTheSameTrailAgain() = runTest {
        val (_, tracker) = createArmedTracker()

        access.access = BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.NEEDS_PRECISE_LOCATION)
        assertThat(watch.isWatching).isFalse()
        assertThat(store.stored?.hikeId).isEqualTo(hike.id)

        access.access = BackgroundLocationAccess.ALL_THE_TIME
        tracker.refreshAccess()
        assertThat(tracker.arming.value.status).isEqualTo(BackgroundTrailTrackingStatus.WATCHING)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun accessWithdrawnWhileClosedIsNoticedByTheNextDeliveryAndStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()
        access.access = BackgroundLocationAccess.NONE

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(watch.isWatching).isFalse()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun afterARebootTheStoredTrailIsWatchedAgainAndItsArrivalIsConfirmed() = runTest {
        createArmedTracker()
        // The phone restarts: the process and Android's location request are both gone.
        watch.forgetRegistration()
        val (controller, tracker) = createTracker()

        tracker.rearm()
        assertThat(watch.isWatching).isTrue()
        assertThat(tracker.arming.value.armed?.hikeId).isEqualTo(hike.id)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.arrivingTrail?.hikeId).isEqualTo(hike.id)
    }

    @Test
    fun deletingTheArmedHikeLeavesNoFence() = runTest {
        val (_, tracker) = createArmedTracker()

        hikeRepository.replaceHikes(emptyList())

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aHikeDeletedWhileTheAppWasClosedStandsDownAtItsArrival() = runTest {
        store = FakeArmedTrailStore(requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS)).copy(seenAway = true))
        hikeRepository.replaceHikes(emptyList())
        val (controller, tracker) = createTracker()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aLaunchOnATemporaryLibraryKeepsTheArmingThoughTheHikeReadsAsGone() = runTest {
        val armed = requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS)).copy(seenAway = true)
        store = FakeArmedTrailStore(armed)
        // The library could not be opened: the stand-in is empty, the hike is still on disk.
        hikeRepository.replaceHikes(emptyList())

        val (_, tracker) = createTracker(libraryStorage = TEMPORARY_LIBRARY)

        assertThat(tracker.arming.value.armed).isEqualTo(armed)
        assertThat(store.stored).isEqualTo(armed)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun anArrivalOnATemporaryLibraryStartsNothingAndForgetsNothing() = runTest {
        val armed = requireNotNull(ArmedTrail.of(hike, START_TIME_MILLIS)).copy(seenAway = true)
        store = FakeArmedTrailStore(armed)
        hikeRepository.replaceHikes(emptyList())
        val (controller, tracker) = createTracker(libraryStorage = TEMPORARY_LIBRARY)

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(notifier.notified).isEmpty()
        assertThat(store.stored).isEqualTo(armed)
        assertThat(watch.isWatching).isTrue()
    }

    @Test
    fun turningTheSwitchOffForgetsTheTrailAndADeliveryStillInFlightStartsNothing() = runTest {
        val (controller, tracker) = createArmedTracker()

        settings.setBackgroundTrailTrackingEnabled(false)
        assertThat(store.stored).isNull()
        assertThat(watch.isWatching).isFalse()

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
    }

    @Test
    fun followThisTrailTurnedOffStandsTheArmingDown() = runTest {
        val (controller, tracker) = createArmedTracker()

        val followOff = hike.copy(autoFollowEnabled = false)
        hikeRepository.replaceHikes(listOf(followOff))
        controller.attachForegroundHike(followOff, profile)

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun aWalkTheOpenScreenStartsSpendsTheArming() = runTest {
        val (controller, tracker) = createArmedTracker()
        controller.attachForegroundHike(hike, profile)

        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
    }

    @Test
    fun whenAndroidRefusesTheServiceTheHikerIsToldTheyArrived() = runTest {
        val (controller, tracker) = createArmedTracker()
        serviceBridge.nextEnsureStartedError = IllegalStateException("Background start not allowed")

        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        assertThat(notifier.notified.map { it.hikeId }).containsExactly(hike.id)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.arrivingTrail).isNull()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(tracker.arming.value.armed).isNull()
        assertThat(watch.isWatching).isFalse()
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

    @Test
    fun aWalkStartedOnArrivalAsksForNoWeatherUntilTheAppIsOpened() = runTest {
        val (controller, tracker) = createArmedTracker()
        followWeatherOf(controller)
        controller.onAppForegrounded()
        controller.onAppBackgrounded()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        assertThat(controller.sessionState.value.isConfirmingArrival).isTrue()

        walkAlong(300.0, 400.0, 500.0, 600.0)
        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(weather.isUntouched).isTrue()

        controller.onAppForegrounded()
        walkAlong(700.0)
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Walking(hike.id))
        assertThat(weather.moves).hasSize(1)

        // Opened once, the walk is the hiker's: swiping the app away again changes nothing.
        controller.onAppBackgrounded()
        walkAlong(800.0)
        assertThat(weather.moves).hasSize(2)
        assertThat(controller.endWalk(null)).isInstanceOf(TrailWalkEnd.Kept::class.java)
        assertThat(weather.sessions)
            .containsExactly(WeatherAlertSession.Walking(hike.id), WeatherAlertSession.Browsing)
            .inOrder()
    }

    @Test
    fun anArrivalThatGaveUpWithTheAppClosedLeavesNoPositionWithTheWeather() = runTest {
        val (controller, tracker) = createArmedTracker()
        followWeatherOf(controller)
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))
        testScheduler.advanceTimeBy(ArrivalConfirmation.GIVE_UP_AFTER_MILLIS + 1L)
        assertThat(controller.sessionState.value.isConfirmingArrival).isFalse()

        // A fix still on its way as the GPS stopped.
        walkAlong(300.0)

        assertThat(weather.isUntouched).isTrue()
    }

    @Test
    fun aWalkStartedOnArrivalWithTheAppOnScreenHasItsWeatherFollowed() = runTest {
        val (controller, tracker) = createArmedTracker()
        followWeatherOf(controller)
        controller.onAppForegrounded()
        tracker.onBackgroundFix(fixAt(TestFixtures.TRAIL_POINTS[3]))

        walkAlong(300.0, 400.0, 500.0, 600.0)

        assertThat(controller.sessionState.value.isFollowing).isTrue()
        assertThat(weather.moves).hasSize(4)
        assertThat(weather.sessions).containsExactly(WeatherAlertSession.Walking(hike.id))
    }

    /** The weather as the application feeds it, with no screen; see [HikeWeatherSync]. */
    private fun TestScope.followWeatherOf(controller: DefaultTrailWalkController) {
        HikeWeatherSync(
            recordingController = recordingController,
            trailWalkController = controller,
            locationFeed = locationFeed,
            weatherRepository = weather,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            applicationScope = CoroutineScope(
                backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)
            )
        ).start()
    }

    /** GPS fixes [alongMeters] along the trail, half a minute apart, on foot. */
    private suspend fun TestScope.walkAlong(vararg alongMeters: Double) {
        for (meters in alongMeters) {
            clock.advanceBy(Duration.ofSeconds(30))
            val point = requireNotNull(profile.coordinateAt(meters))
            locationFeed.emitFix(
                LocationFix(
                    latitude = point.latitude,
                    longitude = point.longitude,
                    timestampEpochMillis = hikeClock.nowEpochMillis() - 1_000L,
                    horizontalAccuracyMeters = 6.0,
                    speedMps = 1.3
                )
            )
            testScheduler.runCurrent()
        }
    }

    /**
     * A tracker armed for the hike in the app, and then told by a first delivery that the hiker is
     * elsewhere: the trail was armed from home, so being at it later is an arrival.
     */
    private suspend fun TestScope.createArmedTracker(
        junctionProvider: TrailJunctionProvider = NoJunctions
    ): Pair<DefaultTrailWalkController, BackgroundTrailTracker> {
        val created = createTracker(junctionProvider)
        created.first.attachForegroundHike(hike, profile)
        created.first.detachForegroundHike(hike.id)
        created.second.onBackgroundFix(fixAt(FAR_FROM_TRAIL))
        assertThat(watch.isWatching).isTrue()
        assertThat(store.stored?.seenAway).isTrue()
        return created
    }

    private fun TestScope.createTracker(
        junctionProvider: TrailJunctionProvider = NoJunctions,
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ): Pair<DefaultTrailWalkController, BackgroundTrailTracker> {
        hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = settings,
            clock = hikeClock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        val controller = DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settings,
            weatherRepository = weather,
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            serviceBridge = serviceBridge,
            hikeReminderController = reminderController,
            junctionProvider = junctionProvider,
            junctionVoice = SilentJunctionVoice(),
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope,
            giveUpAlarm = giveUpAlarm
        )
        val tracker = BackgroundTrailTracker(
            userSettingsRepository = settings,
            hikeRepository = hikeRepository,
            trailWalkController = controller,
            recordingController = recordingController,
            store = store,
            watch = watch,
            accessSource = access,
            allowancesSource = allowances,
            notifier = notifier,
            clock = hikeClock,
            libraryStorage = libraryStorage,
            applicationScope = scope
        )
        tracker.start()
        return controller to tracker
    }

    /** A background delivery: a little old, as they are, and by default carrying a walking speed. */
    private fun fixAt(coordinate: GeoCoordinate, speedMps: Double? = 1.3, accuracyMeters: Double = 15.0) = LocationFix(
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        timestampEpochMillis = hikeClock.nowEpochMillis() - FIX_AGE_MILLIS,
        horizontalAccuracyMeters = accuracyMeters,
        speedMps = speedMps
    )

    private object NoJunctions : TrailJunctionProvider {
        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead =
            TrailJunctionRead(emptyList())
    }

    private object NoOfflineArchives : OfflineTileArchiveSource {
        override val archiveRevision: StateFlow<Long> = MutableStateFlow(0L)
        override val maximumBasemapZoom: StateFlow<Int> = MutableStateFlow(0)
        override val maximumExtrasZoom: StateFlow<Int> = MutableStateFlow(0)
        override fun readBasemapTile(address: TileAddress): ByteArray? = null
        override fun readExtrasTile(address: TileAddress): ByteArray? = null
        override fun containsTile(address: TileAddress): Boolean = false
    }

    private class RecordingGiveUpAlarm : ArrivalGiveUpAlarm {
        var scheduledAt: Long? = null

        override fun schedule(atElapsedMillis: Long) {
            scheduledAt = atElapsedMillis
        }

        override fun cancel() {
            scheduledAt = null
        }
    }

    private class RecordingArrivalNotifier : TrailArrivalNotifier {
        val notified = mutableListOf<ArmedTrail>()

        override fun notifyArrival(armed: ArmedTrail) {
            notified += armed
        }
    }

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus = kotlinx.coroutines.flow.MutableStateFlow(
            app.openhikes.core.model.JunctionSpeechStatus.READY
        )

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val START_TIME_MILLIS = 1_781_510_400_000L
        const val FIX_AGE_MILLIS = 20_000L
        val TEMPORARY_LIBRARY = LibraryStorage { LibraryStorageState.TEMPORARY }

        /** Several kilometers from the Thumsee loop. */
        val FAR_FROM_TRAIL = GeoCoordinate(latitude = 47.69, longitude = 12.78)
    }
}
