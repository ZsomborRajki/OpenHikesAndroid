package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingDistanceAccumulator
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DefaultTrailWalkControllerTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: WalkTestHikeRepository
    private lateinit var settingsRepository: LocalFakeUserSettingsRepository
    private lateinit var weatherRepository: LocalFakeWeatherRepository
    private lateinit var reminderNotifier: LocalFakeHikeReminderNotifier
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var recordingController: LocalFakeRecordingController
    private lateinit var serviceBridge: LocalFakeServiceBridge
    private lateinit var notificationPoster: RecordingNotificationPoster
    private lateinit var notificationController: LiveUpdateNotificationController
    private lateinit var voice: RecordingJunctionVoice
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile
    private var stubJunctions: List<TrailJunction> = emptyList()

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        hike = Hike(
            id = HikeId("thumsee-1"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
        profile = RouteProfile.from(hike.route)
        hikeRepository = WalkTestHikeRepository(listOf(hike))
        settingsRepository = LocalFakeUserSettingsRepository()
        weatherRepository = LocalFakeWeatherRepository()
        reminderNotifier = LocalFakeHikeReminderNotifier()
        locationFeed = LocalFakeLocationFeed()
        recordingController = LocalFakeRecordingController()
        serviceBridge = LocalFakeServiceBridge()
        notificationPoster = RecordingNotificationPoster()
        val context = ApplicationProvider.getApplicationContext<Context>()
        notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(context),
            poster = notificationPoster,
            clock = clock
        )
        voice = RecordingJunctionVoice()
        stubJunctions = emptyList()
    }

    @Test
    fun autoStartsAfterMovingAlongTrailPausesResumesAndEndsIntoHistory() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        // Off-trail fix starts nothing.
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 1_000L)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()

        // Walk first 4 Thumsee points (116 m > 100 m minimum, 2+ outward steps) -> auto-starts!
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coord, stepMillis = 2_000L)
        }
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.sessionState.value.startNotice?.hikeId).isEqualTo(hike.id)
        assertThat(serviceBridge.ensureStartedCount).isAtLeast(1)

        // Dismissing pill does not end the walk.
        controller.dismissStartNotice()
        assertThat(controller.sessionState.value.startNotice).isNull()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        // Pause -> Resume -> End keeps walk row.
        assertThat(controller.pause()).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(controller.resume()).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        val end = controller.endWalk()
        assertThat(end).isInstanceOf(TrailWalkEnd.Kept::class.java)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.observeWalks(hike.id).first()).hasSize(1)
        assertThat(serviceBridge.stopServiceCount).isAtLeast(1)
    }

    @Test
    fun startByHandOffTrailHasNoStartPillAndFollowOffKeepsAccruingWhileParkingChart() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.sessionState.value.startNotice).isNull()

        emitCoordinate(TestFixtures.TRAIL_POINTS[0], stepMillis = 2_000L)
        val initialMarker = controller.progressState.value.followMarkerDistanceMeters
        assertThat(initialMarker).isNotNull()
        assertThat(controller.progressState.value.direction).isNull()

        // Turn Follow This Trail OFF: chart marker must stay parked while coverage & metersLeft still advance.
        controller.setAutoFollowEnabled(hike.id, false)
        val beforeLeft = controller.progressState.value.metersLeft
        emitCoordinate(TestFixtures.TRAIL_POINTS[3], stepMillis = 2_000L)

        assertThat(controller.progressState.value.metersLeft).isLessThan(beforeLeft)
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isEqualTo(initialMarker)
        assertThat(controller.progressState.value.timeLeftMark).isNotNull()
        assertThat(controller.progressState.value.direction).isEqualTo(TrailWalkDirection.TOWARDS_END)

        emitCoordinate(TestFixtures.TRAIL_POINTS[0], stepMillis = 2_000L)
        assertThat(controller.progressState.value.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)
        assertThat(controller.progressState.value.routeRevision).isEqualTo(TrailWalkRecord.routeRevision(hike.route))
    }

    @Test
    fun aMatchedWalkSaysWhatItStillHasToClimbAndAWalkWithNoHeightsCannot() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.progressState.value.ascentLeftMeters).isNull()

        emitCoordinate(TestFixtures.TRAIL_POINTS[0], stepMillis = 2_000L)

        val ascentLeft = checkNotNull(controller.progressState.value.ascentLeftMeters)
        assertThat(ascentLeft).isAtLeast(0.0)
        assertThat(ascentLeft).isAtMost(checkNotNull(profile.elevation.gainMeters))
    }

    @Test
    fun aWalkOnARouteWithNoHeightsLeavesTheClimbAheadUnknown() = runTest {
        val flat = hike.copy(
            id = HikeId("thumsee-no-heights"),
            route = hike.route.map { it.copy(elevationMeters = null) }
        )
        val flatProfile = RouteProfile.from(flat.route)
        hikeRepository = WalkTestHikeRepository(listOf(flat))
        val controller = createController()
        controller.attachForegroundHike(flat, flatProfile)
        assertThat(controller.startByHand(flat.id)).isTrue()

        emitCoordinate(TestFixtures.TRAIL_POINTS[0], stepMillis = 2_000L)

        assertThat(controller.progressState.value.metersLeft).isNotNull()
        assertThat(controller.progressState.value.ascentLeftMeters).isNull()
    }

    @Test
    fun endUnderMinimumDiscardsAndFollowRearmAllowsFreshAutoStart() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        assertThat(controller.startByHand(hike.id)).isTrue()
        val end = controller.endWalk()
        assertThat(end).isEqualTo(TrailWalkEnd.Discarded)
        assertThat(hikeRepository.observeWalks(hike.id).first()).isEmpty()

        // Without rearming, walking along the same trail does not immediately restart.
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coord, stepMillis = 2_000L)
        }
        assertThat(controller.sessionState.value.isWalkActive).isFalse()

        // Turning auto-follow ON rearms auto-start.
        controller.setAutoFollowEnabled(hike.id, true)
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coord, stepMillis = 2_000L)
        }
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun refusesPauseAndEndWhenPersistenceFailsLeavingWalkActive() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        hikeRepository.nextPersistFailure = IOException("Disk full")
        assertThat(controller.pause()).isFalse()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        hikeRepository.nextFinishFailure = IOException("Disk full")
        assertThat(controller.endWalk()).isEqualTo(TrailWalkEnd.Refused)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun refusesManualStartWhenFirstCheckpointFailsSoRelaunchAgreesNoWalkIsUnderWay() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        // An earlier denial is settled by the fine grant Start checks, so only the save failure is left.
        controller.onLocationPermissionDenied(hasCoarse = false)

        hikeRepository.nextPersistFailure = IOException("Disk full")
        assertThat(controller.startByHand(hike.id)).isFalse()

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.permissionIssue).isNull()
        assertThat(controller.progressState.value.hikeId).isNull()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(notificationPoster.postCount).isEqualTo(0)
        val relaunched = createController()
        relaunched.restoreAtLaunch()
        assertThat(relaunched.sessionState.value.isWalkActive).isFalse()

        // Trying again once the write goes through starts a walk that is on disk.
        assertThat(controller.startByHand(hike.id)).isTrue()
        val walkKey = checkNotNull(controller.sessionState.value.activeWalkKey)
        val saved = hikeRepository.getOpenWalksInProgress().getOrThrow().single()
        assertThat(saved.startedAtEpochMillis).isEqualTo(walkKey.startedAtEpochMillis)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
    }

    @Test
    fun automaticStartWhoseFirstCheckpointFailsStaysOffUntilAFreshStartIsSaved() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        hikeRepository.nextPersistFailure = IOException("Disk full")
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coord, stepMillis = 2_000L)
        }

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.sessionState.value.startNotice).isNull()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(notificationPoster.postCount).isEqualTo(0)

        // Walking on along the trail confirms a fresh start, which is saved before it shows.
        for (meters in listOf(150.0, 210.0, 270.0)) {
            emitCoordinate(checkNotNull(profile.coordinateAt(meters)), stepMillis = 2_000L)
        }
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.sessionState.value.startNotice?.hikeId).isEqualTo(hike.id)
        val saved = hikeRepository.getOpenWalksInProgress().getOrThrow().single()
        assertThat(saved.startedAtEpochMillis)
            .isEqualTo(controller.sessionState.value.activeWalkKey?.startedAtEpochMillis)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
    }

    @Test
    fun clearsFirstCheckpointWhenForegroundServiceCannotStart() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        serviceBridge.nextEnsureStartedError = IllegalStateException("Not allowed in background")
        assertThat(controller.startByHand(hike.id)).isFalse()

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        val relaunched = createController()
        relaunched.restoreAtLaunch()
        assertThat(relaunched.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun keepsTheWalkPausedWhenItsFirstCheckpointCannotBeTakenBackAfterServiceRefusal() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        serviceBridge.nextEnsureStartedError = IllegalStateException("Not allowed in background")
        hikeRepository.nextClearFailure = IOException("Disk full")
        // The checkpoint stays on disk, so the walk is kept, paused, instead of reported as never started.
        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(controller.sessionState.value.isWalkActive).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow().single().phase)
            .isEqualTo(TrailWalkPhase.PAUSED)
        val relaunched = createController()
        relaunched.restoreAtLaunch()
        assertThat(relaunched.sessionState.value.walkedHikeId).isEqualTo(hike.id)
    }

    @Test
    fun offTrailDwellRaisesQuestionAndJunctionWarningsSpeakAheadCue() = runTest {
        stubJunctions = listOf(
            TrailJunction(
                distanceMeters = 120.0,
                towardsEnd = JunctionManeuver.KEEP_LEFT,
                towardsStart = JunctionManeuver.TURN_RIGHT
            )
        )
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        testScheduler.advanceUntilIdle()
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()
        assertThat(voice.messages).contains("Junction warnings on")

        // Move along trail toward junction at 120 m -> ahead cue fires.
        emitCoordinate(profile.coordinateAt(0.0)!!, stepMillis = 2_000L)
        emitCoordinate(profile.coordinateAt(40.0)!!, stepMillis = 2_000L)
        assertThat(voice.messages.any { it.startsWith("Keep left at the fork in ") }).isTrue()

        // Depart off-trail for >= 2 minutes -> off-trail question raised once.
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 2_000L)
        assertThat(controller.sessionState.value.offTrailQuestion).isNull()
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 125_000L)
        assertThat(controller.sessionState.value.offTrailQuestion?.hikeId).isEqualTo(hike.id)

        controller.keepFollowingAfterOffTrail()
        assertThat(controller.sessionState.value.offTrailQuestion).isNull()
    }

    @Test
    fun restoreAtLaunchAdoptsRecentWalkAndAbandonsStaleWalk() = runTest {
        val recentRecord = TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = START_TIME_MILLIS - 60_000L,
            lastMatchedAtEpochMillis = START_TIME_MILLIS - 30_000L,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(200.0),
            routeDistanceMeters = hike.distanceMeters,
            routeRevision = TrailWalkRecord.routeRevision(hike.route)
        )
        hikeRepository.seedOpenWalk(recentRecord)
        val controller = createController()
        controller.restoreAtLaunch()
        assertThat(controller.sessionState.value.walkedHikeId).isEqualTo(hike.id)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        // Stale > 24h walk closes as ABANDONED on launch at its lastActivityAt.
        val staleController = createController()
        val staleTime = START_TIME_MILLIS - TrailWalkPolicy.STALE_AT_LAUNCH_AFTER_MILLIS - 60_000L
        hikeRepository.seedOpenWalk(
            recentRecord.copy(
                startedAtEpochMillis = staleTime - 600_000L,
                lastMatchedAtEpochMillis = staleTime
            )
        )
        staleController.restoreAtLaunch()
        assertThat(staleController.sessionState.value.isWalkActive).isFalse()
        val savedWalk = hikeRepository.observeWalks(hike.id).first().first()
        assertThat(savedWalk.endReason).isEqualTo(TrailWalkEndReason.ABANDONED)
        assertThat(savedWalk.endedAtEpochMillis).isEqualTo(staleTime)
    }

    @Test
    fun recordingActiveBlocksStartingWalkAndOutranksFollowingNotification() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        recordingController.start()

        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun deniesStartResumeAndPausesRestoredWalkWhenFineLocationMissing() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        locationFeed.setPermission(LocationPermissionStatus.DENIED)
        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.permissionIssue).isEqualTo(TrailWalkPermissionIssue.LOCATION_DENIED)

        locationFeed.setPermission(LocationPermissionStatus.GRANTED_COARSE)
        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(controller.sessionState.value.permissionIssue)
            .isEqualTo(TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED)

        // Start cleanly with fine permission, pause, then revoke before resume.
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.pause()).isTrue()
        val startsBeforeDeniedResume = serviceBridge.ensureStartedCount
        locationFeed.setPermission(LocationPermissionStatus.DENIED)
        assertThat(controller.resume()).isFalse()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(startsBeforeDeniedResume)
        assertThat(controller.sessionState.value.permissionIssue).isEqualTo(TrailWalkPermissionIssue.LOCATION_DENIED)

        // Restoring an open FOLLOWING walk with coarse-only permission pauses safely without starting FGS.
        val openRecord = TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = START_TIME_MILLIS - 60_000L,
            lastMatchedAtEpochMillis = START_TIME_MILLIS - 10_000L,
            routeDistanceMeters = hike.distanceMeters,
            routeRevision = TrailWalkRecord.routeRevision(hike.route),
            walkId = "restored-coarse-walk"
        )
        hikeRepository.seedOpenWalk(openRecord)
        val restoredController = createController()
        val startsBeforeRestore = serviceBridge.ensureStartedCount
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_COARSE)
        restoredController.restoreAtLaunch()
        assertThat(restoredController.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(startsBeforeRestore)
        assertThat(restoredController.sessionState.value.permissionIssue)
            .isEqualTo(TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED)
    }

    @Test
    fun publishesWalkSessionBeforeStartingForegroundService() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        val observedPhases = mutableListOf<TrailWalkPhase?>()
        serviceBridge.onEnsureStarted = { observedPhases.add(controller.sessionState.value.phase) }

        // A manual start must publish FOLLOWING before ensureStarted(); a resume shows the pause
        // it is in until Android has let the service run.
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.pause()).isTrue()
        assertThat(controller.resume()).isTrue()
        assertThat(controller.endWalk()).isEqualTo(TrailWalkEnd.Discarded)
        controller.setAutoFollowEnabled(hike.id, true)

        // Automatic start must also publish FOLLOWING before ensureStarted().
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coord, stepMillis = 2_000L)
        }
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(observedPhases).containsExactly(
            TrailWalkPhase.FOLLOWING,
            TrailWalkPhase.PAUSED,
            TrailWalkPhase.FOLLOWING
        ).inOrder()
    }

    @Test
    fun restoreAtLaunchClearsOpenWalkAlreadyCommittedToHistory() = runTest {
        val record = TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = START_TIME_MILLIS - 120_000L,
            lastMatchedAtEpochMillis = START_TIME_MILLIS - 10_000L,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(250.0),
            routeDistanceMeters = hike.distanceMeters,
            routeRevision = TrailWalkRecord.routeRevision(hike.route),
            walkId = "already-finished-walk"
        )
        hikeRepository.finishWalk(record, START_TIME_MILLIS - 5_000L, TrailWalkEndReason.ENDED)
        hikeRepository.seedOpenWalk(record)

        val controller = createController()
        controller.restoreAtLaunch()

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(0)
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(hikeRepository.observeWalks(hike.id).first()).hasSize(1)
    }

    @Test
    fun restoresPreviewLocationFeedWhenRecordingRelinquishesIt() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()

        recordingController.start()
        locationFeed.stopUpdates()
        recordingController.discard()

        assertThat(locationFeed.activeProfile.value).isNotNull()
    }

    @Test
    fun anOpenTrailScreenLeftBehindHomeStopsWatchingGpsUntilTheAppComesBack() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()

        // With location allowed all the time, a screen left open would otherwise keep GPS on.
        controller.onAppBackgrounded()
        assertThat(locationFeed.activeProfile.value).isNull()

        controller.onAppForegrounded()
        assertThat(locationFeed.activeProfile.value).isNotNull()
    }

    @Test
    fun ignoresStaleAndLowConfidenceFixesForAutoStartAndGuidance() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        // Four on-trail fixes with 350 m horizontal uncertainty and 0 speed must not start a walk.
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            clock.advanceBy(java.time.Duration.ofSeconds(2))
            locationFeed.emitFix(
                LocationFix(
                    latitude = coord.latitude,
                    longitude = coord.longitude,
                    timestampEpochMillis = clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 350.0,
                    speedMps = 0.0
                )
            )
        }
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isNull()

        // Four stale fixes (> 30 s old) with good accuracy must also be ignored.
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            clock.advanceBy(java.time.Duration.ofSeconds(2))
            locationFeed.emitFix(
                LocationFix(
                    latitude = coord.latitude,
                    longitude = coord.longitude,
                    timestampEpochMillis = clock.now().toEpochMilli() - 60_000L,
                    horizontalAccuracyMeters = 5.0,
                    speedMps = 1.4
                )
            )
        }
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun onHikeRouteChangedEndsActiveWalkWithRouteChangedReason() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.sessionState.value.isWalkActive).isTrue()

        // Advance along the trail so the walk has recorded progress before the route changes.
        for (coord in TestFixtures.TRAIL_POINTS) {
            emitCoordinate(coord, stepMillis = 15_000L)
        }

        controller.onHikeRouteChanged(hike.id, newRoute = hike.route.dropLast(1))

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.savedWalks().last().endReason).isEqualTo(TrailWalkEndReason.ROUTE_CHANGED)
    }

    @Test
    fun expectedWalkGuardsRejectStaleWalksUnderEngineMutex() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        val firstWalkKey = checkNotNull(controller.sessionState.value.activeWalkKey)

        assertThat(controller.endWalk(firstWalkKey)).isEqualTo(TrailWalkEnd.Discarded)
        clock.advanceBy(java.time.Duration.ofSeconds(10))
        assertThat(controller.startByHand(hike.id)).isTrue()
        val secondWalkKey = checkNotNull(controller.sessionState.value.activeWalkKey)
        assertThat(secondWalkKey).isNotEqualTo(firstWalkKey)

        assertThat(controller.pause(firstWalkKey)).isEqualTo(TrailWalkPhaseChange.STALE)
        assertThat(controller.endWalk(firstWalkKey)).isEqualTo(TrailWalkEnd.Stale)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(secondWalkKey)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)

        assertThat(controller.pause(secondWalkKey)).isEqualTo(TrailWalkPhaseChange.CHANGED)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(controller.resume(firstWalkKey)).isEqualTo(TrailWalkPhaseChange.STALE)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)

        assertThat(controller.resume(secondWalkKey)).isEqualTo(TrailWalkPhaseChange.CHANGED)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(controller.endWalk(secondWalkKey)).isEqualTo(TrailWalkEnd.Discarded)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun offTrailQuestionBindsToWalkStartTimeAndConsumeLastEndedWalkMatchesWalkId() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        val firstWalkKey = checkNotNull(controller.sessionState.value.activeWalkKey)

        // Cover enough distance to save a walk result when ended.
        for (coord in TestFixtures.TRAIL_POINTS) {
            emitCoordinate(coord, stepMillis = 15_000L)
        }
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 2_000L)
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 125_000L)
        val firstQuestion = checkNotNull(controller.sessionState.value.offTrailQuestion)
        assertThat(firstQuestion.walkKey).isEqualTo(firstWalkKey)

        // Write refusal leaves both the walk and its off-trail question active until retried.
        hikeRepository.nextFinishFailure = IOException("Disk full")
        assertThat(controller.endWalk(firstWalkKey)).isEqualTo(TrailWalkEnd.Refused)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(firstWalkKey)
        assertThat(controller.sessionState.value.offTrailQuestion?.walkKey).isEqualTo(firstWalkKey)

        val endedFirst = controller.endWalk(firstWalkKey) as TrailWalkEnd.Kept
        assertThat(controller.sessionState.value.lastEndedWalk?.id).isEqualTo(endedFirst.walk.id)

        // Start and trigger off-trail question on a second walk sharing the same hike ID.
        clock.advanceBy(java.time.Duration.ofSeconds(10))
        assertThat(controller.startByHand(hike.id)).isTrue()
        val secondWalkKey = checkNotNull(controller.sessionState.value.activeWalkKey)
        assertThat(secondWalkKey).isNotEqualTo(firstWalkKey)

        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 2_000L)
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 125_000L)
        val secondQuestion = checkNotNull(controller.sessionState.value.offTrailQuestion)
        assertThat(secondQuestion.walkKey).isEqualTo(secondWalkKey)

        // Stale Keep Following and stale endWalk for walk 1 must not touch walk 2.
        controller.keepFollowingAfterOffTrail(firstWalkKey)
        assertThat(controller.sessionState.value.offTrailQuestion?.walkKey).isEqualTo(secondWalkKey)
        assertThat(controller.endWalk(firstWalkKey)).isEqualTo(TrailWalkEnd.Stale)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(secondWalkKey)

        // Consuming an unrelated walk ID leaves the active ended walk intact.
        for (coord in TestFixtures.TRAIL_POINTS) {
            emitCoordinate(coord, stepMillis = 15_000L)
        }
        val endedSecond = controller.endWalk(secondWalkKey) as TrailWalkEnd.Kept
        controller.consumeLastEndedWalk(endedFirst.walk.id)
        assertThat(controller.sessionState.value.lastEndedWalk?.id).isEqualTo(endedSecond.walk.id)
        controller.consumeLastEndedWalk(endedSecond.walk.id)
        assertThat(controller.sessionState.value.lastEndedWalk).isNull()
    }

    @Test
    fun handOffToRecordingCarriesWhatTheWalkCoveredAndEndsItAtItsLastMatch() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(recordingController.letGoOfUnclaimedWalkCount).isEqualTo(1)
        val walkKey = checkNotNull(controller.sessionState.value.activeWalkKey)
        for (coord in TestFixtures.TRAIL_POINTS) {
            emitCoordinate(coord, stepMillis = 15_000L)
        }
        val lastMatchMillis = clock.now().toEpochMilli()
        // Off the trail for a while before the hiker answers.
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 2_000L)
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 125_000L)

        // Another walk's key ends nothing and carries nothing.
        val stale = controller.handOffToRecording(walkKey.copy(startedAtEpochMillis = 1L))
        assertThat(stale).isEqualTo(TrailWalkHandOff(end = TrailWalkEnd.Stale, seed = null))

        // A refused end leaves the walk under way and hands nothing over.
        hikeRepository.nextFinishFailure = IOException("Disk full")
        assertThat(controller.handOffToRecording(walkKey)).isEqualTo(
            TrailWalkHandOff(end = TrailWalkEnd.Refused, seed = null)
        )
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(walkKey)

        val handOff = controller.handOffToRecording(walkKey)
        val kept = handOff.end as TrailWalkEnd.Kept
        val seed = checkNotNull(handOff.seed)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(kept.walk.endedAtEpochMillis).isEqualTo(lastMatchMillis)
        assertThat(seed.startedAtEpochMillis).isEqualTo(walkKey.startedAtEpochMillis)
        assertThat(seed.points.first().timestampEpochMillis).isEqualTo(walkKey.startedAtEpochMillis)
        assertThat(seed.points.last().timestampEpochMillis).isEqualTo(lastMatchMillis)
        assertThat(seed.points.all { it.hasFlag(RecordingPointFlags.CARRIED) }).isTrue()
        val carried = RecordingDistanceAccumulator().apply { seed.points.forEach(::append) }
        assertThat(carried.distanceMeters).isWithin(1.0).of(kept.walk.coverage.walkedMeters)
    }

    @Test
    fun hikeScreenClosedRightAfterItOpenedStaysClosedEvenWhenTheirCoroutinesRunOutOfOrder() = runTest {
        val dispatcher = HeldDispatcher()
        val controller = createController(dispatcher)

        // Opened, then straight away closed: the close's coroutine can reach the lock first.
        controller.attachForegroundHike(hike, profile)
        controller.detachForegroundHike(hike.id)
        dispatcher.runNewestFirst()

        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun hikeScreenOpenedRightAfterItClosedStaysOpenEvenWhenTheirCoroutinesRunOutOfOrder() = runTest {
        val dispatcher = HeldDispatcher()
        val controller = createController(dispatcher)
        controller.attachForegroundHike(hike, profile)
        dispatcher.runInOrder()
        assertThat(locationFeed.activeProfile.value).isNotNull()

        // Closed, then straight back open: the open's coroutine can reach the lock first.
        controller.detachForegroundHike(hike.id)
        controller.attachForegroundHike(hike, profile)
        dispatcher.runNewestFirst()

        assertThat(locationFeed.activeProfile.value).isNotNull()
        for (coord in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coord, stepMillis = 2_000L)
            dispatcher.runInOrder()
        }
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    private fun TestScope.createController(
        dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler)
    ): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        val reminderController = DefaultHikeReminderController(
            notifier = reminderNotifier,
            userSettingsRepository = settingsRepository,
            clock = hikeClock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        return DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settingsRepository,
            weatherRepository = weatherRepository,
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = notificationController,
            outings = OutingOwner(serviceBridge).also { it.recorderIs(recordingController.state) { false } },
            hikeReminderController = reminderController,
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<TrailJunction>
                ): TrailJunctionRead = TrailJunctionRead(stubJunctions)
            },
            junctionVoice = voice,
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
    }

    private suspend fun emitCoordinate(coordinate: GeoCoordinate, stepMillis: Long) {
        clock.advanceBy(java.time.Duration.ofMillis(stepMillis))
        locationFeed.emitFix(
            LocationFix(
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 6.0,
                elevationMeters = 535.0,
                speedMps = 1.4
            )
        )
    }

    /** Holds every dispatched coroutine until the test runs them, in order or newest first. */
    internal class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held.addLast(block)
        }

        fun runInOrder() {
            while (held.isNotEmpty()) held.removeFirst().run()
        }

        fun runNewestFirst() {
            val waiting = held.toList().asReversed()
            held.clear()
            waiting.forEach { it.run() }
            runInOrder()
        }
    }

    private class RecordingJunctionVoice : JunctionVoice {
        private val statusFlow = kotlinx.coroutines.flow.MutableStateFlow(
            app.openhikes.core.model.JunctionSpeechStatus.READY
        )
        override val speechStatus: kotlinx.coroutines.flow.StateFlow<app.openhikes.core.model.JunctionSpeechStatus> =
            statusFlow
        val messages = ArrayList<String>()

        override fun speak(prompt: JunctionSpeechPrompt) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            messages.add(JunctionCueFormatter.formatSpokenPrompt(context, prompt))
        }

        override fun stopSpeaking() = Unit
    }

    private class RecordingNotificationPoster : NotificationPoster {
        var postCount: Int = 0
        var cancelCount: Int = 0

        override fun canPostPromotedNotifications(): Boolean = true

        override fun post(notificationId: Int, notification: android.app.Notification) {
            postCount += 1
        }

        override fun cancel(notificationId: Int) {
            cancelCount += 1
        }
    }

    @Suppress("TooManyFunctions")
    internal class WalkTestHikeRepository(initialHikes: List<Hike>) : app.openhikes.core.data.HikeRepository {
        private val hikesFlow = kotlinx.coroutines.flow.MutableStateFlow(initialHikes)
        private val walksFlow = kotlinx.coroutines.flow.MutableStateFlow<List<app.openhikes.core.model.HikeWalk>>(
            emptyList()
        )
        private val openWalks = LinkedHashMap<HikeId, TrailWalkRecord>()
        var nextPersistFailure: Throwable? = null
        var nextClearFailure: Throwable? = null
        var nextFinishFailure: Throwable? = null

        /** Refuses the next look for open walks, as at a launch that cannot read them. */
        var nextOpenWalksFailure: Throwable? = null
        var nextHistoryReadFailure: Throwable? = null
        var nextHikeReadFailure: Throwable? = null
        var nextHikeReadGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var hikeReads = 0
            private set

        /** No walk can be ended, as on a full phone until there is room again. */
        var refusesEndings: Boolean = false

        /** Holds the next walk write until completed, as a busy database would. */
        var nextPersistGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        /**
         * What is asked of the store for a walk is done at once, and the next of these holds its reply,
         * as a busy database would: whoever asked can be gone by the time it is told.
         */
        val walkReplies = ArrayDeque<kotlinx.coroutines.CompletableDeferred<Unit>>()
        var nextAutoFollowFailure: Throwable? = null

        /** Each Follow write is stored at once, and the next of these holds its reply, as a busy database would. */
        val autoFollowReplies = ArrayDeque<kotlinx.coroutines.CompletableDeferred<Unit>>()

        fun seedOpenWalk(record: TrailWalkRecord) {
            openWalks[HikeId(record.hikeId)] = record
        }

        fun openWalk(hikeId: HikeId): TrailWalkRecord? = openWalks[hikeId]

        fun savedWalks(): List<app.openhikes.core.model.HikeWalk> = walksFlow.value

        override val hikes: kotlinx.coroutines.flow.Flow<List<app.openhikes.core.model.HikeSummary>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        override val libraryLines: kotlinx.coroutines.flow.Flow<List<app.openhikes.core.model.LibraryLine>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        override val totalsInvalidation: kotlinx.coroutines.flow.Flow<Long> =
            kotlinx.coroutines.flow.MutableStateFlow(0L)

        override val libraryOutingsInvalidation: kotlinx.coroutines.flow.Flow<Long> =
            kotlinx.coroutines.flow.MutableStateFlow(0L)

        override val trailVersions: kotlinx.coroutines.flow.Flow<Map<HikeId, app.openhikes.core.model.TrailVersion>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptyMap())

        override fun observeHike(hikeId: HikeId): kotlinx.coroutines.flow.Flow<Hike?> = hikesFlow.map { hikes ->
            hikeReads++
            // A read already underway can return its snapshot even after a screen has closed.
            nextHikeReadGate?.let { gate ->
                nextHikeReadGate = null
                withContext(NonCancellable) { gate.await() }
            }
            nextHikeReadFailure?.also { nextHikeReadFailure = null }?.let { throw it }
            hikes.firstOrNull { it.id == hikeId }
        }

        override fun observeDisplayTitle(hikeId: HikeId): kotlinx.coroutines.flow.Flow<String?> =
            hikesFlow.map { hikes -> hikes.firstOrNull { it.id == hikeId }?.displayTitle }

        override fun observeMapRoute(
            hikeId: HikeId
        ): kotlinx.coroutines.flow.Flow<app.openhikes.core.model.HikeMapRoute?> = kotlinx.coroutines.flow.flowOf(null)

        /** The library as it is now: a hike left out reads as deleted, one changed as edited. */
        fun replaceHikes(hikes: List<Hike>) {
            hikesFlow.value = hikes
        }

        private val committedLines = mutableMapOf<HikeId, String>()

        fun commitRoute(hike: Hike) {
            committedLines[hike.id] = TrailWalkRecord.routeRevision(hike.route)
            replaceHikes(listOf(hike))
        }

        override fun isCommittedRoute(hikeId: HikeId, revision: String): Boolean = committedLines[hikeId] == revision

        override fun isRouteSuperseded(hikeId: HikeId, revision: String): Boolean =
            committedLines[hikeId]?.let { it != revision } == true

        override fun observeLocalState(hikeId: HikeId) = kotlinx.coroutines.flow.flowOf(null)

        override fun observeWalks(hikeId: HikeId) = kotlinx.coroutines.flow.flowOf(
            walksFlow.value.filter { it.hikeId == hikeId }
        )

        override fun observeWalkWithHike(hikeId: HikeId, walkId: String) = error("Unused")

        override fun observeWalk(walkId: String) = kotlinx.coroutines.flow.flow {
            nextHistoryReadFailure?.also { nextHistoryReadFailure = null }?.let { throw it }
            emit(walksFlow.value.firstOrNull { it.id == walkId })
        }

        override suspend fun importGpxBytes(bytes: ByteArray, fileName: String?, chooser: GpxTrackChooser) =
            error("Unused")
        override suspend fun importGpxUri(uriString: String, chooser: GpxTrackChooser) = error("Unused")
        override suspend fun importCommunityTrail(
            listing: app.openhikes.core.model.CommunityListing,
            route: List<app.openhikes.core.model.RouteCoordinate>,
            commonsPhotos: List<app.openhikes.core.model.CommonsTrailPhoto>
        ) = error("Unused")
        override fun observeMissingCommunityPhotoCount(hikeId: HikeId) = error("Unused")
        override suspend fun retryCommunityPhotoImport(
            hikeId: HikeId,
            stagedPhotos: List<app.openhikes.core.model.CommonsTrailPhoto>
        ) = error("Unused")
        override suspend fun renameHike(hikeId: HikeId, draftTitle: String) = error("Unused")
        override suspend fun updateRouteStyle(hikeId: HikeId, style: app.openhikes.core.model.RouteStyleUpdate) =
            error("Unused")
        override suspend fun saveTrailBreakdowns(
            hikeId: HikeId,
            expectedRouteRevision: String,
            breakdowns: app.openhikes.core.model.HikeTrailBreakdowns
        ): Result<Boolean> = Result.success(false)
        override suspend fun fillHikeElevation(
            hikeId: HikeId,
            samples: app.openhikes.core.model.RouteHeightSamples
        ): Result<Boolean> = Result.success(false)
        override suspend fun setAutoFollowEnabled(
            hikeId: HikeId,
            enabled: Boolean,
            expectedGeneration: Long?
        ): Result<Unit> {
            val failure = when {
                hikeGeneration(hikeId) != expectedGeneration -> NoSuchElementException(hikeId.value)
                nextAutoFollowFailure != null -> nextAutoFollowFailure.also { nextAutoFollowFailure = null }
                hikesFlow.value.none { it.id == hikeId } -> NoSuchElementException(hikeId.value)
                else -> null
            }
            if (failure != null) return Result.failure(failure)
            hikesFlow.value = hikesFlow.value.map { if (it.id == hikeId) it.copy(autoFollowEnabled = enabled) else it }
            autoFollowReplies.removeFirstOrNull()?.await()
            return Result.success(Unit)
        }

        override suspend fun saveWalkInProgress(
            hikeId: HikeId,
            record: TrailWalkRecord?,
            mayCommit: (() -> Boolean)?
        ): Result<Unit> {
            nextPersistGate?.also { nextPersistGate = null }?.await()
            val failure = nextPersistFailure?.also { nextPersistFailure = null }
                ?: nextClearFailure?.takeIf { record == null }?.also { nextClearFailure = null }
            return when {
                failure != null -> Result.failure(failure)
                record != null && mayCommit?.invoke() == false ->
                    Result.failure(IllegalStateException("Walk checkpoint withdrawn"))
                else -> {
                    if (record == null) openWalks.remove(hikeId) else openWalks[hikeId] = record
                    walkReplies.removeFirstOrNull()?.await()
                    Result.success(Unit)
                }
            }
        }

        override suspend fun getOpenWalksInProgress(): Result<List<TrailWalkRecord>> {
            nextOpenWalksFailure?.also { nextOpenWalksFailure = null }?.let { return Result.failure(it) }
            val open = openWalks.values.toList()
            walkReplies.removeFirstOrNull()?.await()
            return Result.success(open)
        }

        override suspend fun finishWalk(
            record: TrailWalkRecord,
            endedAtEpochMillis: Long,
            reason: TrailWalkEndReason,
            expectedGeneration: Long?
        ): Result<app.openhikes.core.model.HikeWalk?> {
            if (expectedGeneration != hikeGeneration(HikeId(record.hikeId))) return Result.success(null)
            return finishCurrentWalk(record, endedAtEpochMillis, reason)
        }

        private suspend fun finishCurrentWalk(
            record: TrailWalkRecord,
            endedAtEpochMillis: Long,
            reason: TrailWalkEndReason
        ): Result<app.openhikes.core.model.HikeWalk?> {
            val failure = nextFinishFailure?.also { nextFinishFailure = null }
                ?: IllegalStateException("Disk full").takeIf { refusesEndings }
            if (failure != null) return Result.failure(failure)
            val hikeId = HikeId(record.hikeId)
            if (openWalks[hikeId]?.durableWalkId == record.durableWalkId) openWalks.remove(hikeId)
            val walk = if (record.coverage.meetsMinimum) {
                app.openhikes.core.model.HikeWalk(
                    id = record.durableWalkId,
                    hikeId = HikeId(record.hikeId),
                    startedAtEpochMillis = record.startedAtEpochMillis,
                    endedAtEpochMillis = endedAtEpochMillis,
                    distanceMeters = record.coverage.coveredMeters,
                    durationSeconds = record.activeSeconds(endedAtEpochMillis),
                    coveredIntervals = record.coverage.intervals,
                    furthestDistanceMeters = record.coverage.furthestDistanceMeters,
                    routeDistanceMeters = record.routeDistanceMeters,
                    endReason = reason,
                    routeRevision = record.routeRevision
                ).also { saved ->
                    walksFlow.value = walksFlow.value.filterNot { it.id == saved.id } + saved
                }
            } else {
                null
            }
            walkReplies.removeFirstOrNull()?.await()
            return Result.success(walk)
        }

        private val generations = mutableMapOf<HikeId, Long>()

        fun restoreHike(hike: Hike) {
            openWalks.remove(hike.id)
            generations[hike.id] = (generations[hike.id] ?: 0L) + 1
            commitRoute(hike)
        }

        override fun hikeGeneration(hikeId: HikeId): Long? =
            generations[hikeId]?.takeIf { hikesFlow.value.any { hike -> hike.id == hikeId } }

        override suspend fun deleteHike(hikeId: HikeId) = error("Unused")
        override suspend fun saveSharedHike(
            hike: app.openhikes.core.model.SharedHike,
            hikeId: HikeId,
            dateEpochMillis: Long
        ): Result<Hike?> = error("Unused")
        override suspend fun hasStoredWatchWalk(hikeId: HikeId): Boolean = error("Unused")
        override suspend fun saveWatchWalk(
            hikeId: HikeId,
            title: String,
            startedAtEpochMillis: Long,
            endedAtEpochMillis: Long,
            prepared: app.openhikes.core.model.PreparedRecording
        ): Result<Hike?> = error("Unused")
        override suspend fun saveDrawnTrail(
            title: String,
            distanceMeters: Double,
            route: List<app.openhikes.core.model.RouteCoordinate>,
            madeOnEpochMillis: Long,
            places: List<app.openhikes.core.model.TrailPoint>,
            commonsPhotos: List<app.openhikes.core.model.CommonsTrailPhoto>,
            hikeId: HikeId
        ) = error("Unused")
        override suspend fun createOrClaimRecordingDraft(hikeId: HikeId, startedAtEpochMillis: Long, title: String) =
            error("Unused")
        override suspend fun finalizeRecordingDraft(
            hikeId: HikeId,
            title: String,
            customName: String?,
            startedAtEpochMillis: Long,
            endedAtEpochMillis: Long,
            prepared: app.openhikes.core.model.PreparedRecording
        ) = error("Unused")
        override suspend fun deleteRecordingDraft(hikeId: HikeId) = error("Unused")
        override suspend fun deleteOwnedOrphanedRecordingDrafts(exceptHikeId: HikeId?) = error("Unused")
        override suspend fun loadRouteEditSources(hikeId: HikeId) = error("Unused")
        override suspend fun applyRouteEdit(
            hikeId: HikeId,
            expectedCurrentRoute: List<app.openhikes.core.model.RouteCoordinate>,
            edited: app.openhikes.core.model.EditedLine
        ) = error("Unused")
        override suspend fun revertRouteEdit(
            hikeId: HikeId,
            expectedCurrentRoute: List<app.openhikes.core.model.RouteCoordinate>
        ) = error("Unused")
        override suspend fun markRouteChecksLooked(
            hikeId: HikeId,
            expectedCurrentRoute: List<app.openhikes.core.model.RouteCoordinate>,
            expectedEdit: app.openhikes.core.model.RouteEdit
        ) = error("Unused")
        override suspend fun addPlace(hikeId: HikeId, place: app.openhikes.core.model.TrailPoint) = Result.success(true)
        override suspend fun editPlace(
            hikeId: HikeId,
            placeId: String,
            name: String,
            symbol: app.openhikes.core.model.TrailPlaceSymbol?,
            note: String,
            coordinate: app.openhikes.core.model.GeoCoordinate?
        ) = Result.success(true)
        override suspend fun removePlace(hikeId: HikeId, placeId: String) = Result.success(Unit)
        override suspend fun saveCustomHikeOrder(orderedIds: List<HikeId>): Result<Unit> = Result.success(Unit)
        override suspend fun clearCustomHikeOrder(): Result<Unit> = Result.success(Unit)
        override suspend fun validateElevationMetrics(hikeIds: List<HikeId>): Result<Boolean> = Result.success(false)
        override suspend fun computeLibraryTotals(
            asOfEpochMillis: Long,
            zoneId: java.time.ZoneId
        ): Result<app.openhikes.core.model.LibraryTotals> = error("Unused")

        override suspend fun computeLibraryHistory(
            asOfEpochMillis: Long,
            zoneId: java.time.ZoneId
        ): Result<app.openhikes.core.model.LibraryHistory> = error("Unused")
        override suspend fun addCameraPhoto(
            hikeId: HikeId,
            rawBytes: ByteArray,
            capturedAtEpochMillis: Long?,
            coordinate: GeoCoordinate?,
            placeId: String?,
            saveToSystemLibrary: Boolean,
            photoId: String
        ) = error("Unused")
        override suspend fun addPickedPhoto(
            hikeId: HikeId,
            bytes: ByteArray,
            assetLocalIdentifier: String?,
            fallbackCoordinate: GeoCoordinate?,
            placeId: String?,
            photoId: String
        ) = error("Unused")
        override suspend fun addPickedPhotoUri(
            hikeId: HikeId,
            uriString: String,
            fallbackCoordinate: GeoCoordinate?,
            placeId: String?
        ) = error("Unused")
        override suspend fun addDiscoveredPhoto(
            hikeId: HikeId,
            bytes: ByteArray,
            match: app.openhikes.core.model.LibraryPhotoMatch,
            expectedPlanFingerprint: Long
        ) = error("Unused")
        override suspend fun removePhoto(hikeId: HikeId, photoId: String) = Result.success(Unit)
        override suspend fun readPhotoBytes(photo: app.openhikes.core.model.HikePhoto): ByteArray? = null
        override suspend fun readPhotoThumbnailBytes(photo: app.openhikes.core.model.HikePhoto): ByteArray? = null
        override suspend fun hasPhotoFile(photo: app.openhikes.core.model.HikePhoto): Boolean = false
        override suspend fun prepareSharePhotoFile(
            hikeTitle: String,
            positionOneBased: Int,
            photo: app.openhikes.core.model.HikePhoto
        ) = error("Unused")
        override suspend fun exportHikeArchiveToUri(
            hikeId: HikeId,
            uriString: String,
            allowedMissingPhotoIds: Set<String>,
            requiredPhotoIds: Set<String>
        ) = error("Unused")
        override suspend fun prepareShareFile(
            hikeId: HikeId,
            format: app.openhikes.core.model.HikeExportFormat,
            allowedMissingPhotoIds: Set<String>
        ) = error("Unused")
        override suspend fun measurePhotoStorageBytes(): Long = 0L
        override suspend fun reclaimOrphanedPhotos(): Result<Int> = Result.success(0)
        override suspend fun seedFixtureIfConfigured(): HikeId? = null
    }

    private companion object {
        const val START_TIME_MILLIS = 1_780_000_000_000L
    }
}
