package app.openhikes.core.location

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.DefaultTrailWalkControllerTest.HeldDispatcher
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The walk keeps the hiker's latest *Follow This Trail* and junction warnings choice over a read of
 * the store taken before it and delivered after it; see [HikerChoices].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikerChoicesTest {
    private val recordingController = LocalFakeRecordingController()
    private lateinit var clock: TestClock
    private lateinit var hikeRepository: DefaultTrailWalkControllerTest.WalkTestHikeRepository
    private lateinit var locationFeed: LocalFakeLocationFeed
    private lateinit var hike: Hike
    private lateinit var profile: RouteProfile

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
        hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        locationFeed = LocalFakeLocationFeed()
    }

    @Test
    fun aCopyOfTheHikeReadWhileFollowWasOffDoesNotUndoTurningItBackOn() = runTest {
        val controller = createController()
        val followOff = hike.copy(autoFollowEnabled = false)
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.setAutoFollowEnabled(hike.id, false)).isTrue()
        controller.attachForegroundHike(followOff, profile)
        assertThat(locationFeed.activeProfile.value).isNull()

        // Back on; the hike screen's read taken while Follow was still off reaches the walk after it.
        assertThat(controller.setAutoFollowEnabled(hike.id, true)).isTrue()
        controller.attachForegroundHike(followOff, profile)

        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aDownloadedFollowChangeOverridesAWarmChoiceAndLateReads() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.setAutoFollowEnabled(hike.id, true)).isTrue()
        assertThat(locationFeed.activeProfile.value).isNotNull()

        controller.commitSyncedFollow(hike.id, false) {
            hikeRepository.setAutoFollowEnabled(hike.id, false).isSuccess
        }
        assertThat(locationFeed.activeProfile.value).isNull()
        controller.attachForegroundHike(hike.copy(autoFollowEnabled = false), profile)
        controller.attachForegroundHike(hike, profile)
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun disconnectWhileAReadiedDownloadWaitsForTheRouteWriterCannotCommitIt() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.setAutoFollowEnabled(hike.id, true)).isTrue()
        val writer = Mutex(locked = true)
        val waiting = CompletableDeferred<Unit>()
        var committed = false
        val download = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.commitSyncedFollow(hike.id, false) {
                waiting.complete(Unit)
                writer.withLock {
                    committed = true
                    true
                }
            }
        }
        waiting.await()
        download.cancel()
        writer.unlock()
        download.join()

        assertThat(committed).isFalse()
        // The rejected download cannot make an earlier screen read override our stored choice.
        controller.attachForegroundHike(hike.copy(autoFollowEnabled = false), profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()
    }

    @Test
    fun disconnectAfterAdmissionStillAppliesTheFollowChoiceThatWasWritten() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.setAutoFollowEnabled(hike.id, true)).isTrue()
        val admitted = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val download = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.commitSyncedFollow(hike.id, false) {
                withContext(NonCancellable) {
                    admitted.complete(Unit)
                    finish.await()
                    hikeRepository.setAutoFollowEnabled(hike.id, false).isSuccess
                }
            }
        }
        admitted.await()
        download.cancel()
        finish.complete(Unit)
        download.join()

        assertThat(hikeRepository.observeHike(hike.id).first()?.autoFollowEnabled).isFalse()
        controller.attachForegroundHike(hike, profile)
        assertThat(locationFeed.activeProfile.value).isNull()
    }

    @Test
    fun aLocalFollowWriteWaitsForTheDownloadedHikeToCommit() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        val reply = CompletableDeferred<Unit>()
        hikeRepository.autoFollowReplies.add(reply)
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val download = launch(dispatcher) {
            controller.commitSyncedFollow(hike.id, false) {
                hikeRepository.setAutoFollowEnabled(hike.id, false).isSuccess
            }
        }
        val screen = launch(dispatcher) { controller.setAutoFollowEnabled(hike.id, true) }
        runCurrent()
        assertThat(screen.isCompleted).isFalse()
        reply.complete(Unit)
        runCurrent()
        assertThat(download.isCompleted && screen.isCompleted).isTrue()
        assertThat(hikeRepository.observeHike(hike.id).first()?.autoFollowEnabled).isTrue()
        controller.attachForegroundHike(hike.copy(autoFollowEnabled = false), profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()
    }

    @Test
    fun aCopyOfTheHikeReadWhileFollowWasOnDoesNotUndoTurningItOff() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        assertThat(controller.setAutoFollowEnabled(hike.id, false)).isTrue()
        controller.attachForegroundHike(hike, profile)

        assertThat(locationFeed.activeProfile.value).isNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
    }

    @Test
    fun anOlderCopySentJustBeforeFollowComesBackOnStillLosesWhenTheirCoroutinesRunOutOfOrder() = runTest {
        val dispatcher = HeldDispatcher()
        val controller = createController(dispatcher)
        val followOff = hike.copy(autoFollowEnabled = false)
        controller.attachForegroundHike(followOff, profile)
        dispatcher.runInOrder()
        assertThat(locationFeed.activeProfile.value).isNull()

        // The screen sends its copy again, then Follow is stored on: the change can reach the lock first.
        controller.attachForegroundHike(followOff, profile)
        val saving = launch { assertThat(controller.setAutoFollowEnabled(hike.id, true)).isTrue() }
        runCurrent()
        dispatcher.runNewestFirst()
        runCurrent()
        assertThat(saving.isCompleted).isTrue()

        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail(afterEachFix = dispatcher::runInOrder)
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun theRestOfANewCopyIsTakenWhileFollowStaysAsTheHikerLeftIt() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.setAutoFollowEnabled(hike.id, false)).isTrue()

        // Renamed on its screen meanwhile: the new name is taken, Follow stays off.
        val renamed = hike.copy(customName = "Morning Loop", autoFollowEnabled = false)
        hikeRepository.replaceHikes(listOf(renamed))
        controller.attachForegroundHike(renamed.copy(autoFollowEnabled = true), profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(controller.sessionState.value.walkedHikeTitle).isEqualTo("Morning Loop")
        emitCoordinate(TestFixtures.TRAIL_POINTS[0])
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isNull()
    }

    @Test
    fun aDeletedHikeTakesTheHikersFollowChoiceWithIt() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.setAutoFollowEnabled(hike.id, false)).isTrue()
        controller.onHikeDeleted(hike.id)

        // A hike under the same id again, as a restored library brings it back, follows what it says.
        controller.attachForegroundHike(hike, profile)

        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun twoScreensSavingFollowAtOnceLeaveTheWalkOnTheValueStoredLast() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        val closedScreensReply = CompletableDeferred<Unit>()
        val nextScreensReply = CompletableDeferred<Unit>()
        hikeRepository.autoFollowReplies.addAll(listOf(closedScreensReply, nextScreensReply))
        val screens = UnconfinedTestDispatcher(testScheduler)

        // A screen closed with Back is still saving Follow off on a busy database when the hike's
        // next screen saves it back on. The second reply comes back first.
        val closedScreen = launch(screens) { controller.setAutoFollowEnabled(hike.id, false) }
        val nextScreen = launch(screens) { controller.setAutoFollowEnabled(hike.id, true) }
        nextScreensReply.complete(Unit)
        closedScreensReply.complete(Unit)
        runCurrent()

        assertThat(closedScreen.isCompleted && nextScreen.isCompleted).isTrue()
        val stored = hikeRepository.observeHike(hike.id).first()?.autoFollowEnabled
        assertThat(stored).isTrue()
        // The screen's next read of the store agrees with the walk.
        controller.attachForegroundHike(hike.copy(autoFollowEnabled = stored == true), profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aFollowChangeStoredJustBeforeItsHikeIsDeletedIsForgottenWithIt() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        val reply = CompletableDeferred<Unit>()
        hikeRepository.autoFollowReplies.add(reply)

        // Follow is stored off, and the hike is deleted before the write's reply comes back.
        val saving = launch(UnconfinedTestDispatcher(testScheduler)) { controller.setAutoFollowEnabled(hike.id, false) }
        controller.onHikeDeleted(hike.id)
        reply.complete(Unit)
        runCurrent()
        assertThat(saving.isCompleted).isTrue()

        // Restored under the same id, the hike follows what it says.
        controller.attachForegroundHike(hike, profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()
    }

    @Test
    fun aFollowTapWaitingForTheEngineCannotWriteToTheRestoredHike() = runTest {
        val dispatcher = HeldDispatcher()
        val controller = createController(dispatcher)
        hikeRepository.restoreHike(hike)
        val saving = async(UnconfinedTestDispatcher(testScheduler)) {
            controller.setAutoFollowEnabled(hike.id, false)
        }
        assertThat(saving.isCompleted).isFalse()
        hikeRepository.replaceHikes(emptyList())
        hikeRepository.restoreHike(hike)
        dispatcher.runInOrder()
        assertThat(saving.await()).isFalse()
        assertThat(hikeRepository.observeHike(hike.id).first()?.autoFollowEnabled).isTrue()
    }

    @Test
    fun aLateFollowReplyCannotChangeAHikeRestoredUnderTheSameId() = runTest {
        val controller = createController()
        hikeRepository.restoreHike(hike)
        controller.attachForegroundHike(hike, profile)
        val reply = CompletableDeferred<Unit>()
        hikeRepository.autoFollowReplies.add(reply)
        val saving = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.setAutoFollowEnabled(hike.id, false)
        }
        assertThat(hikeRepository.observeHike(hike.id).first()?.autoFollowEnabled).isFalse()
        hikeRepository.replaceHikes(emptyList())
        controller.onHikeDeleted(hike.id)
        val restored = hike.copy(customName = "Restored", autoFollowEnabled = true)
        hikeRepository.restoreHike(restored)
        controller.attachForegroundHike(restored, profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()

        reply.complete(Unit)
        saving.join()
        runCurrent()
        assertThat(hikeRepository.observeHike(hike.id).first()?.autoFollowEnabled).isTrue()
        assertThat(locationFeed.activeProfile.value).isNotNull()
        controller.attachForegroundHike(restored, profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()
    }

    @Test
    fun aFollowSaveCancelledAfterTheStoreTookItLeavesTheWalkToWhatTheStoreHolds() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.setAutoFollowEnabled(hike.id, false)).isTrue()
        val reply = CompletableDeferred<Unit>()
        hikeRepository.autoFollowReplies.add(reply)

        // Back on: the store takes it, and the caller is cancelled before the reply comes back.
        val saving = launch(UnconfinedTestDispatcher(testScheduler)) { controller.setAutoFollowEnabled(hike.id, true) }
        saving.cancel()
        runCurrent()
        assertThat(saving.isCancelled).isTrue()
        val stored = hikeRepository.observeHike(hike.id).first()
        assertThat(stored?.autoFollowEnabled).isTrue()

        // The screen's next read of the store is what the walk follows, not the choice before it.
        controller.attachForegroundHike(stored!!, profile)
        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aFollowChangeTheStoreRefusesIsNotKept() = runTest {
        val controller = createController()
        controller.attachForegroundHike(hike, profile)

        // Refused, as a hike the library does not hold is: the walk keeps what the store holds.
        hikeRepository.nextAutoFollowFailure = NoSuchElementException(hike.id.value)
        assertThat(controller.setAutoFollowEnabled(hike.id, false)).isFalse()
        controller.attachForegroundHike(hike, profile)

        assertThat(locationFeed.activeProfile.value).isNotNull()
        walkOntoTheTrail()
        assertThat(controller.sessionState.value.phase).isEqualTo(TrailWalkPhase.FOLLOWING)
    }

    @Test
    fun aSettingsReadTakenBeforeJunctionWarningsCameOnDoesNotTurnThemBackOff() = runTest {
        val delivered = MutableStateFlow(UserSettings())
        val controller = createController(userSettings = LocalGatedUserSettingsRepository(delivered))
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()

        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        // Read when the distance unit changed, just before warnings were stored on, and delivered after.
        delivered.value = UserSettings(
            units = RegionalUnits(distance = DistanceUnit.IMPERIAL),
            junctionWarningsEnabled = false
        )

        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()
        delivered.value = UserSettings(
            units = RegionalUnits(distance = DistanceUnit.IMPERIAL),
            junctionWarningsEnabled = true
        )
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isTrue()
    }

    /** Settings closed at once: the walk must not go on warning by the choice before the one stored. */
    @Test
    fun aJunctionWarningsSaveWhoseScreenClosesOnceItIsStoredStillReachesTheWalk() = runTest {
        val settings = LocalFakeUserSettingsRepository()
        val controller = createController(userSettings = settings)
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(controller.setJunctionWarningsEnabled(true)).isTrue()
        val reply = CompletableDeferred<Unit>()
        settings.nextJunctionWarningsReply = reply

        val saving = launch(UnconfinedTestDispatcher(testScheduler)) { controller.setJunctionWarningsEnabled(false) }
        saving.cancel()
        reply.complete(Unit)
        runCurrent()

        assertThat(saving.isCancelled).isTrue()
        assertThat(settings.userSettings.first().junctionWarningsEnabled).isFalse()
        assertThat(controller.sessionState.value.isJunctionWarningsEnabled).isFalse()
    }

    @Test
    fun delayedRecordingSaveDoesNotSuppressAutoFollowOnARestoredCopy() = runTest {
        assertThat(walkAfterRecordingSave(restoreBeforeDelivery = true).sessionState.value.walkedHikeId)
            .isEqualTo(hike.id)
    }

    @Test
    fun recordingSaveStillSuppressesAutoFollowOnTheOriginalHike() = runTest {
        assertThat(walkAfterRecordingSave(restoreBeforeDelivery = false).sessionState.value.isWalkActive).isFalse()
    }

    private suspend fun TestScope.walkAfterRecordingSave(restoreBeforeDelivery: Boolean): DefaultTrailWalkController {
        val dispatcher = HeldDispatcher()
        val controller = createController(dispatcher)
        dispatcher.runInOrder()
        hikeRepository.restoreHike(hike)
        recordingController.completedSave.value = CompletedRecordingSave(
            hike.id.value,
            hike.id,
            hikeRepository.hikeGeneration(hike.id)
        )
        if (restoreBeforeDelivery) {
            hikeRepository.replaceHikes(emptyList())
            controller.onHikeDeleted(hike.id)
            hikeRepository.restoreHike(hike)
        }
        controller.attachForegroundHike(hike, profile, hikeRepository.hikeGeneration(hike.id))
        dispatcher.runInOrder()

        walkOntoTheTrail(dispatcher::runInOrder)
        return controller
    }

    /** The trail's first four points, two seconds apart: enough to start a walk on its own. */
    private suspend fun walkOntoTheTrail(afterEachFix: () -> Unit = {}) {
        for (coordinate in TestFixtures.TRAIL_POINTS.take(4)) {
            emitCoordinate(coordinate)
            afterEachFix()
        }
    }

    private fun TestScope.createController(
        dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
        userSettings: UserSettingsRepository = LocalFakeUserSettingsRepository()
    ): DefaultTrailWalkController {
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = LocalFakeUserSettingsRepository(),
            clock = hikeClock,
            applicationScope = scope
        ).apply {
            hasActiveRecording = { recordingController.state.value.isActive }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        return DefaultTrailWalkController(
            clock = hikeClock,
            hikeRepository = hikeRepository,
            userSettingsRepository = userSettings,
            weatherRepository = LocalFakeWeatherRepository(),
            locationFeed = locationFeed,
            recordingController = recordingController,
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(context),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = reminderController,
            junctionProvider = object : TrailJunctionProvider {
                override suspend fun junctionsAlong(
                    profile: RouteProfile,
                    earlier: List<TrailJunction>
                ): TrailJunctionRead = TrailJunctionRead(emptyList())
            },
            junctionVoice = SilentJunctionVoice(),
            appReviewPrompt = FakeAppReviewPrompt(),
            applicationScope = scope
        )
    }

    private suspend fun emitCoordinate(coordinate: GeoCoordinate) {
        clock.advanceBy(Duration.ofSeconds(2))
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

    private class SilentJunctionVoice : JunctionVoice {
        override val speechStatus: StateFlow<JunctionSpeechStatus> = MutableStateFlow(JunctionSpeechStatus.READY)

        override fun speak(prompt: JunctionSpeechPrompt) = Unit

        override fun stopSpeaking() = Unit
    }

    private companion object {
        const val START_TIME_MILLIS = 1_767_225_600_000L
    }
}
