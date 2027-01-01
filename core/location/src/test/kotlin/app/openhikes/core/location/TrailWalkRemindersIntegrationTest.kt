package app.openhikes.core.location

import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.HikeReminderPayload
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.PlacedWeatherBadge
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.WalkDaylight
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkRemindersIntegrationTest {
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var settingsRepository: LocalFakeUserSettingsRepository
    private lateinit var weatherRepository: LocalFakeWeatherRepository
    private lateinit var reminderNotifier: LocalFakeHikeReminderNotifier
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var serviceBridge: LocalFakeServiceBridge
    private lateinit var recordingController: LocalFakeRecordingController
    private lateinit var notificationPoster: LocalFakeNotificationPoster
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile

    @Before
    fun setUp() {
        clock = TestClock(Instant.ofEpochMilli(START_TIME_MILLIS))
        val parsed = GpxParser.parseAll(TestFixtures.thumseeLoopFastGpxBytes()) as GpxParseResult.Success
        val track = parsed.value.first()
        hike = Hike(
            id = HikeId("thumsee-reminders"),
            title = TestFixtures.THUMSEE_LOOP_FAST_TITLE,
            distanceMeters = track.distanceMeters,
            dateEpochMillis = START_TIME_MILLIS,
            autoFollowEnabled = true,
            route = track.route
        )
        profile = RouteProfile.from(hike.route)
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        settingsRepository = LocalFakeUserSettingsRepository()
        weatherRepository = LocalFakeWeatherRepository()
        reminderNotifier = LocalFakeHikeReminderNotifier()
        locationFeed = LocalFakeLocationFeed()
        serviceBridge = LocalFakeServiceBridge()
        recordingController = LocalFakeRecordingController()
        notificationPoster = LocalFakeNotificationPoster()
    }

    @Test
    fun pausedWalkUsesPausedWatchInBackgroundPostsResumeWalkAndStopsWhenRemindersTurnedOff() = runTest {
        val (controller, reminderController) = createControllers()
        assertThat(controller.startByHand(hike.id)).isTrue()
        emitAtDistance(distanceMeters = 100.0, stepMillis = 15_000L)

        // Pause without foreground hike attached -> switches to PausedWatch.
        assertThat(controller.pause()).isTrue()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

        // Covering 650 m along the trail while paused posts RESUME_WALK.
        emitAtDistance(distanceMeters = 750.0, stepMillis = 600_000L, accuracy = 80.0)
        reminderController.settle()
        assertThat(reminderNotifier.postedKinds).containsExactly(HikeReminderKind.RESUME_WALK)
        val payload = reminderNotifier.postedReminders.single().payload as HikeReminderPayload.ResumeWalk
        assertThat(payload.hikeId).isEqualTo(hike.id)
        assertThat(payload.trailTitle).isEqualTo(hike.displayTitle)

        // Turning Hike Reminders OFF tears down PausedWatch immediately.
        settingsRepository.setHikeRemindersEnabled(false)
        reminderController.settle()
        assertThat(locationFeed.activeProfile.value).isNull()
        assertThat(reminderNotifier.withdrawn).contains(HikeReminderKind.RESUME_WALK)

        // Turning Hike Reminders back ON mid-pause does NOT restart GPS while watch stays disarmed.
        settingsRepository.setHikeRemindersEnabled(true)
        controller.onAppForegrounded()
        reminderController.settle()
        assertThat(reminderController.isWatchingPausedWalk).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()

        // Resuming and pausing again under denied notification permission also disarms PausedWatch.
        assertThat(controller.resume()).isTrue()
        reminderNotifier.isAuthorized = false
        assertThat(controller.pause()).isTrue()
        reminderController.settle()
        assertThat(reminderController.isWatchingPausedWalk).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun aResumeAndroidRefusesLeavesTheStoredPauseAndItsReminderUntilTheNextOneGoesOn() = runTest {
        val (controller, reminderController) = createControllers()
        assertThat(controller.startByHand(hike.id)).isTrue()
        emitAtDistance(distanceMeters = 100.0, stepMillis = 15_000L)
        assertThat(controller.pause()).isTrue()
        emitAtDistance(distanceMeters = 750.0, stepMillis = 600_000L, accuracy = 80.0)
        reminderController.settle()
        assertThat(reminderNotifier.postedKinds).containsExactly(HikeReminderKind.RESUME_WALK)
        val withdrawn = reminderNotifier.withdrawn
        val paused = controller.sessionState.value
        val stored = hikeRepository.getOpenWalksInProgress().getOrThrow().single()

        var storedWhenAsked: TrailWalkRecord? = null
        serviceBridge.onEnsureStarted = {
            storedWhenAsked = hikeRepository.getOpenWalksInProgress().getOrThrow().single()
        }
        serviceBridge.nextEnsureStartedError = SecurityException("Starting FGS with type location requires permissions")
        assertThat(controller.resume()).isFalse()
        reminderController.settle()

        assertThat(storedWhenAsked).isEqualTo(stored)
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow().single()).isEqualTo(stored)
        assertThat(controller.sessionState.value.copy(hapticCue = paused.hapticCue)).isEqualTo(paused)
        assertThat(reminderNotifier.withdrawn).isEqualTo(withdrawn)
        assertThat(reminderController.isWatchingPausedWalk).isTrue()
        assertThat(locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

        assertThat(controller.resume()).isTrue()
        reminderController.settle()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(reminderNotifier.withdrawn.drop(withdrawn.size)).contains(HikeReminderKind.RESUME_WALK)
    }

    @Test
    fun aResumeThatGetsNoLocationLeavesTheReminderUp() = runTest {
        val (controller, reminderController) = createControllers()
        assertThat(controller.startByHand(hike.id)).isTrue()
        emitAtDistance(distanceMeters = 100.0, stepMillis = 15_000L)
        assertThat(controller.pause()).isTrue()
        emitAtDistance(distanceMeters = 750.0, stepMillis = 600_000L, accuracy = 80.0)
        reminderController.settle()
        assertThat(reminderNotifier.postedKinds).containsExactly(HikeReminderKind.RESUME_WALK)
        val withdrawn = reminderNotifier.withdrawn

        locationFeed.startRegistrationResult = { LocationRegistrationResult.ProviderUnavailable("No provider") }
        locationFeed.updateRegistrationResult = { LocationRegistrationResult.ProviderUnavailable("No provider") }
        assertThat(controller.resume()).isFalse()
        reminderController.settle()

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(reminderNotifier.withdrawn).isEqualTo(withdrawn)
    }

    /** The reminder outlived the process that posted it, and is the hiker's way back to the walk. */
    @Test
    fun aPausedWalkRestoredWithoutTheServiceKeepsItsReminderAndStopsWatching() = runTest {
        hikeRepository.seedOpenWalk(pausedRecord())
        serviceBridge.nextEnsureStartedError = IllegalStateException("FGS blocked")
        val (controller, reminderController) = createControllers()

        controller.restoreAtLaunch()
        reminderController.settle()

        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(reminderController.isWatchingPausedWalk).isFalse()
        assertThat(reminderNotifier.withdrawn).doesNotContain(HikeReminderKind.RESUME_WALK)
    }

    @Test
    fun restoringPausedWalkStartsForegroundServiceAndPausedWatchAndDisarmsOnRefusal() = runTest {
        val pausedRecord = pausedRecord()
        hikeRepository.seedOpenWalk(pausedRecord)
        val (controller, reminderController) = createControllers()
        var phaseAtStart: TrailWalkPhase? = null
        serviceBridge.onEnsureStarted = { phaseAtStart = controller.sessionState.value.phase }

        controller.restoreAtLaunch()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(serviceBridge.ensureStartedCount).isEqualTo(1)
        assertThat(phaseAtStart).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(locationFeed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

        emitAtDistance(distanceMeters = 750.0, stepMillis = 600_000L, accuracy = 80.0)
        reminderController.settle()
        assertThat(reminderNotifier.postedKinds).containsExactly(HikeReminderKind.RESUME_WALK)
        assertThat(reminderNotifier.postedReminders.single().target).isEqualTo(
            LiveUpdateActionTarget.Walk(hike.id, pausedRecord.startedAtEpochMillis, pausedRecord.durableWalkId)
        )

        // Refusing foreground service start disarms the paused walk watch without spinning GPS.
        val refusedServiceBridge = LocalFakeServiceBridge().apply {
            onEnsureStarted = { throw IllegalStateException("FGS blocked") }
        }
        serviceBridge = refusedServiceBridge
        locationFeed = LocalFakeLocationFeed()
        hikeRepository.seedOpenWalk(pausedRecord)
        val (refusedController, refusedReminder) = createControllers()
        refusedController.restoreAtLaunch()
        assertThat(refusedReminder.isWatchingPausedWalk).isFalse()
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun walkCrossingCivilDuskPostsAfterDarkOnceAndOffTrailSyncsBannerAndQuestion() = runTest {
        val (controller, reminderController) = createControllers()
        val duskMillis = START_TIME_MILLIS + 45L * 60_000L
        // The weather chip shows a searched place in California while the walked trail's cached snapshot is Bavaria.
        weatherRepository.placedFlow.value = PlacedWeatherBadge(timeZoneId = "America/Los_Angeles")
        weatherRepository.walkDaylightProvider = { _, _ ->
            WalkDaylight(
                daylight = WeatherDaylight(civilDuskEpochMillis = duskMillis),
                timeZoneId = "Europe/Berlin"
            )
        }

        assertThat(controller.startByHand(hike.id)).isTrue()
        emitAtDistance(distanceMeters = 0.0, stepMillis = 15_000L)
        emitAtDistance(distanceMeters = 120.0, stepMillis = 90_000L)
        emitAtDistance(distanceMeters = 240.0, stepMillis = 90_000L)
        reminderController.settle()

        // Pace-calibrated finish for the 9.3 km loop crosses 45-minute dusk -> AFTER_DARK posted once.
        assertThat(reminderNotifier.postedKinds).containsExactly(HikeReminderKind.AFTER_DARK)
        assertThat(reminderNotifier.posted.single().timeZoneId).isEqualTo("Europe/Berlin")

        // Walk off-trail for >= 2 minutes -> posts LEFT_THE_TRAIL AND opens in-app question.
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 10_000L)
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 125_000L)
        reminderController.settle()
        assertThat(reminderNotifier.postedKinds)
            .containsExactly(HikeReminderKind.AFTER_DARK, HikeReminderKind.LEFT_THE_TRAIL)
            .inOrder()
        assertThat(controller.sessionState.value.offTrailQuestion?.hikeId).isEqualTo(hike.id)

        // Rejoining clears both the in-app question and the standing notification.
        emitAtDistance(distanceMeters = 300.0, stepMillis = 20_000L)
        reminderController.settle()
        assertThat(controller.sessionState.value.offTrailQuestion).isNull()
        assertThat(reminderNotifier.withdrawn).contains(HikeReminderKind.LEFT_THE_TRAIL)

        // Ending walk withdraws AFTER_DARK.
        controller.endWalk()
        reminderController.settle()
        assertThat(reminderNotifier.withdrawn).contains(HikeReminderKind.AFTER_DARK)
    }

    @Test
    fun aDepartureIsNotWarnedOfAgainAfterRestartUntilTheHikerReturns() = runTest {
        val (walk, reminders) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()
        emitAtDistance(0.0, 15_000L)
        leaveTheTrail()
        reminders.settle()
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow().single().warnings.offTrail).isTrue()

        backgroundScope.coroutineContext.cancelChildren()
        val (restored, next) = createControllers()
        restored.restoreAtLaunch()
        leaveTheTrail()
        next.settle()
        assertThat(reminderNotifier.postedKinds.count { it == HikeReminderKind.LEFT_THE_TRAIL }).isEqualTo(1)

        emitAtDistance(50.0, 20_000L)
        assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow().single().warnings.offTrail).isFalse()
        leaveTheTrail()
        next.settle()
        assertThat(reminderNotifier.postedKinds.count { it == HikeReminderKind.LEFT_THE_TRAIL }).isEqualTo(2)
    }

    @Test
    fun aRestIsNotTimeOffTheTrail() = runTest {
        val (walk, reminders) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()
        emitAtDistance(0.0, 15_000L)
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 10_000L)
        clock.advanceBy(Duration.ofSeconds(30))
        assertThat(walk.pause()).isTrue()
        clock.advanceBy(Duration.ofHours(1))
        assertThat(walk.resume()).isTrue()

        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 5_000L)
        reminders.settle()
        assertThat(walk.sessionState.value.offTrailQuestion).isNull()
        assertThat(reminderNotifier.postedKinds).doesNotContain(HikeReminderKind.LEFT_THE_TRAIL)

        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 125_000L)
        reminders.settle()
        assertThat(walk.sessionState.value.offTrailQuestion).isNotNull()
        assertThat(reminderNotifier.postedKinds).contains(HikeReminderKind.LEFT_THE_TRAIL)
    }

    @Test
    fun timeWithRemindersOffIsNotTimeOffTheTrail() = runTest {
        val (walk, reminders) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()
        emitAtDistance(0.0, 15_000L)
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 10_000L)
        settingsRepository.setHikeRemindersEnabled(false)
        clock.advanceBy(Duration.ofMinutes(10))
        settingsRepository.setHikeRemindersEnabled(true)

        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 5_000L)
        reminders.settle()
        assertThat(walk.sessionState.value.offTrailQuestion).isNull()
        assertThat(reminderNotifier.postedKinds).doesNotContain(HikeReminderKind.LEFT_THE_TRAIL)
    }

    @Test
    fun aWarningAndroidRefusedIsGivenAfterTheRestThatFollowed() = runTest {
        val (walk, reminders) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()
        emitAtDistance(0.0, 15_000L)
        reminderNotifier.isAuthorized = false
        leaveTheTrail()
        reminders.settle()
        assertThat(reminderNotifier.postedKinds).isEmpty()
        assertThat(walk.pause()).isTrue()
        settingsRepository.setHikeRemindersEnabled(false)
        settingsRepository.setHikeRemindersEnabled(true)
        reminderNotifier.isAuthorized = true
        assertThat(walk.resume()).isTrue()

        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 5_000L)
        reminders.settle()
        assertThat(reminderNotifier.postedKinds).containsExactly(HikeReminderKind.LEFT_THE_TRAIL)
    }

    @Test
    fun aTrailRenamedDuringAPauseIsNamedAnewInTheReminderToResume() = runTest {
        val (walk, reminders) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()
        emitAtDistance(distanceMeters = 100.0, stepMillis = 15_000L)
        assertThat(walk.pause()).isTrue()

        renameTrail()
        // No later update would bring it while the walk rests.
        assertThat(ongoingTitle()).contains(NEW_TITLE)
        emitAtDistance(distanceMeters = 750.0, stepMillis = 600_000L, accuracy = 80.0)
        reminders.settle()

        val payload = reminderNotifier.postedReminders.single().payload as HikeReminderPayload.ResumeWalk
        assertThat(payload.trailTitle).isEqualTo(NEW_TITLE)
    }

    @Test
    fun aTrailRenamedWithItsScreenClosedIsNamedAnewEverywhereAndItsLineIsNotRead() = runTest {
        val (walk, reminders) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()
        emitAtDistance(0.0, 15_000L)
        val routeReads = hikeRepository.hikeReads

        renameTrail()
        assertThat(walk.sessionState.value.walkedHikeTitle).isEqualTo(NEW_TITLE)
        assertThat(ongoingTitle()).contains(NEW_TITLE)

        leaveTheTrail()
        reminders.settle()
        assertThat(walk.sessionState.value.offTrailQuestion?.trailTitle).isEqualTo(NEW_TITLE)
        val warning = reminderNotifier.postedReminders.single().payload as HikeReminderPayload.LeftTheTrail
        assertThat(warning.trailTitle).isEqualTo(NEW_TITLE)
        assertThat(hikeRepository.hikeReads).isEqualTo(routeReads)
    }

    @Test
    fun aRenameReachesAQuestionThatIsUpAndAWarningStillWaitingToBePosted() = runTest {
        val (walk, reminders) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()
        emitAtDistance(0.0, 15_000L)
        reminderNotifier.isAuthorized = false
        leaveTheTrail()
        reminders.settle()

        renameTrail()
        assertThat(walk.sessionState.value.offTrailQuestion?.trailTitle).isEqualTo(NEW_TITLE)
        reminderNotifier.isAuthorized = true
        reminders.onAppForegrounded()
        reminders.settle()

        val warning = reminderNotifier.postedReminders.single().payload as HikeReminderPayload.LeftTheTrail
        assertThat(warning.trailTitle).isEqualTo(NEW_TITLE)
    }

    @Test
    fun aWalkRestoredByANewProcessGoesOnFollowingItsTrailsName() = runTest {
        hikeRepository.seedOpenWalk(pausedRecord())
        renameTrail()
        val (walk, _) = createControllers()
        walk.restoreAtLaunch()
        assertThat(walk.sessionState.value.walkedHikeTitle).isEqualTo(NEW_TITLE)

        hikeRepository.replaceHikes(listOf(hike.copy(customName = "Another Name")))
        assertThat(walk.sessionState.value.walkedHikeTitle).isEqualTo("Another Name")
    }

    @Test
    fun aHikeGoneFromTheLibraryLeavesItsWalkItsNameUntilTheDeletionIsSaid() = runTest {
        val (walk, _) = createControllers()
        assertThat(walk.startByHand(hike.id)).isTrue()

        hikeRepository.replaceHikes(emptyList())
        assertThat(walk.sessionState.value.walkedHikeTitle).isEqualTo(hike.displayTitle)

        walk.onHikeDeleted(hike.id)
        assertThat(walk.sessionState.value.phase).isNull()
    }

    private fun renameTrail() = hikeRepository.replaceHikes(listOf(hike.copy(customName = NEW_TITLE)))

    private fun ongoingTitle(): String =
        checkNotNull(notificationPoster.showing).extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    private suspend fun leaveTheTrail() {
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 10_000L)
        emitCoordinate(TestFixtures.OFF_TRAIL_COORDINATE, stepMillis = 125_000L)
    }

    private fun pausedRecord(): TrailWalkRecord = TrailWalkRecord(
        hikeId = hike.id.value,
        startedAtEpochMillis = START_TIME_MILLIS - 600_000L,
        lastMatchedAtEpochMillis = START_TIME_MILLIS - 120_000L,
        lastFollowedDistanceMeters = 100.0,
        coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(100.0),
        routeDistanceMeters = hike.distanceMeters,
        routeRevision = TrailWalkRecord.routeRevision(hike.route)
    ).pausedAt(START_TIME_MILLIS - 60_000L)

    private fun TestScope.createControllers(): Pair<DefaultTrailWalkController, DefaultHikeReminderController> {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val reminderController = DefaultHikeReminderController(
            notifier = reminderNotifier,
            userSettingsRepository = settingsRepository,
            clock = hikeClock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(context),
            poster = notificationPoster,
            clock = clock
        )
        val controller = DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = settingsRepository,
            weatherRepository = weatherRepository,
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = notificationController,
            outings = OutingOwner(serviceBridge),
            hikeReminderController = reminderController,
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<TrailJunction>
                ): TrailJunctionRead = TrailJunctionRead(emptyList())
            },
            junctionVoice = object : JunctionVoice {
                override val speechStatus = kotlinx.coroutines.flow.MutableStateFlow(
                    app.openhikes.core.model.JunctionSpeechStatus.IDLE
                )
                override fun speak(prompt: JunctionSpeechPrompt) = Unit
                override fun stopSpeaking() = Unit
            },
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
        return controller to reminderController
    }

    private suspend fun emitAtDistance(distanceMeters: Double, stepMillis: Long, accuracy: Double = 6.0) {
        val coordinate = checkNotNull(profile.coordinateAt(distanceMeters))
        emitCoordinate(coordinate, stepMillis, accuracy)
    }

    private suspend fun emitCoordinate(coordinate: GeoCoordinate, stepMillis: Long, accuracy: Double = 6.0) {
        clock.advanceBy(Duration.ofMillis(stepMillis))
        locationFeed.emitFix(
            LocationFix(
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = accuracy,
                elevationMeters = 535.0,
                speedMps = 1.3
            )
        )
    }

    private companion object {
        const val NEW_TITLE = "Lake Loop"
        const val START_TIME_MILLIS = 1_760_000_000_000L
    }
}
