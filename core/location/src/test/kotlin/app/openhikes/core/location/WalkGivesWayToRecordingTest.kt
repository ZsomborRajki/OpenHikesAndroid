package app.openhikes.core.location

import android.app.Notification
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.TrailJunctionRead
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A walk and a recording that begin at the same moment, with both real engines over the one service
 * and the one location feed they share: the recording runs, alone, and nothing is left of the walk.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WalkGivesWayToRecordingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val trail = PausedWalkFixture(clock).hike
    private val recordings = LocalFakeHikeRepository()
    private val trails = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(trail))

    @Test
    fun aRecordingAskedForWhileStartHikeIsStoringItsWalkRunsAlone() = inApp { app ->
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val startHike = async { app.walk.startByHand(trail.id) }
        runCurrent()

        launch { app.recording.start() }
        runCurrent()
        // The recording does not wait for the walk's write.
        assertThat(app.recording.state.value.isRunning).isTrue()
        checkpoint.complete(Unit)

        assertThat(startHike.await()).isFalse()
        assertThatOnlyTheRecordingRuns(app)
        assertThat(trails.savedWalks()).isEmpty()
    }

    @Test
    fun aRecordingStillStartingWhenStartHikeHasStoredItsWalkRunsAlone() = inApp { app ->
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val draft = CompletableDeferred<Unit>().also { recordings.createDraftGate = it }
        val startHike = async { app.walk.startByHand(trail.id) }
        runCurrent()
        launch { app.recording.start() }
        runCurrent()

        checkpoint.complete(Unit)
        assertThat(startHike.await()).isFalse()
        draft.complete(Unit)

        assertThatOnlyTheRecordingRuns(app)
        assertThat(trails.savedWalks()).isEmpty()
    }

    @Test
    fun aRecordingAskedForWhileTheWalkOfAnArrivalIsStoredRunsAloneInTheServiceItAskedFor() = inApp { app ->
        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.CONFIRMING)
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        setOff(app, until = { trails.nextPersistGate == null })

        launch { app.recording.start() }
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        checkpoint.complete(Unit)

        assertThatOnlyTheRecordingRuns(app)
        assertThat(trails.savedWalks()).isEmpty()
    }

    @Test
    fun aRecordingStillStartingWhenTheWalkOfAnArrivalIsStoredRunsAlone() = inApp { app ->
        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.CONFIRMING)
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val draft = CompletableDeferred<Unit>().also { recordings.createDraftGate = it }
        setOff(app, until = { trails.nextPersistGate == null })
        launch { app.recording.start() }
        runCurrent()

        checkpoint.complete(Unit)
        runCurrent()
        draft.complete(Unit)

        assertThatOnlyTheRecordingRuns(app)
        assertThat(trails.savedWalks()).isEmpty()
    }

    @Test
    fun anArrivalThatBecomesAWalkWhileTheLocationQuestionIsUpEndsForTheRecording() = inApp { app ->
        // Android asks about location, which the recorder hears of only with the answer.
        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.CONFIRMING)
        setOff(app, until = { app.walk.sessionState.value.isWalkActive })
        assertThat(app.isFollowing).isTrue()

        launch { app.recording.onPermissionResult(grantedFine = true) }

        assertThatOnlyTheRecordingRuns(app)
    }

    @Test
    fun anArrivalStillWaitingWhenTheLocationQuestionIsAnsweredGivesWay() = inApp { app ->
        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.CONFIRMING)

        launch { app.recording.onPermissionResult(grantedFine = true) }

        assertThatOnlyTheRecordingRuns(app)
    }

    /** Started on the recording screen, which does not ask about the walk: its ground is still kept. */
    @Test
    fun aWalkARecordingEndsKeepsItsGroundAndSaysNothing() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        val felt = app.walk.sessionState.value.hapticCue

        app.recording.start()

        assertThatOnlyTheRecordingRuns(app)
        val walk = trails.savedWalks().single()
        assertThat(walk.hikeId).isEqualTo(trail.id)
        assertThat(walk.endReason).isEqualTo(TrailWalkEndReason.ENDED)
        assertThat(app.walk.sessionState.value.lastEndedWalk).isNull()
        assertThat(app.walk.sessionState.value.hapticCue).isEqualTo(felt)
    }

    @Test
    fun aRecordingThatAndroidRefusesLeavesTheWalkFollowed() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)

        app.engine.serviceBridge.nextEnsureStartedError = SecurityException("Refused")
        app.recording.start()
        runCurrent()

        assertThat(app.recording.state.value.failure).isEqualTo(RecordingFailure.StartRefused)
        assertThat(app.isFollowing).isTrue()
    }

    @Test
    fun aCheckpointTheStoreWouldNotTakeBackIsGoneWithTheNextFix() = inApp { app ->
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val startHike = async { app.walk.startByHand(trail.id) }
        runCurrent()
        launch { app.recording.start() }
        runCurrent()
        trails.nextFinishFailure = IllegalStateException("Disk full")

        checkpoint.complete(Unit)
        assertThat(startHike.await()).isFalse()
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(trails.getOpenWalksInProgress().getOrThrow()).hasSize(1)
        setOff(app, fixes = 1)

        assertThatOnlyTheRecordingRuns(app)
        assertThat(trails.savedWalks()).isEmpty()
    }

    /** The process ended after the recording began and before the walk had given way to it. */
    @Test
    fun aWalkFoundOnDiskBesideARecordingIsNotBroughtBack() {
        val journal = tempFolder.newFolder()
        inApp(journal) { app -> app.startRecording() }
        val walk = PausedWalkFixture(clock).record
        trails.seedOpenWalk(walk.resumedAt(walk.lastStoredAtEpochMillis))

        inApp(journal) { app -> assertThatOnlyTheRecordingRuns(app) }
    }

    /** A slow write holds the walk up, and the hiker has stopped the recording by the time it is done. */
    @Test
    fun aRecordingBeingSavedOnceTheWalkCanGiveWayStillEndsIt() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        val milestone = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val pause = async { app.walk.pause() }
        runCurrent()
        app.startRecording()
        val save = CompletableDeferred<Unit>().also { recordings.finalizeGate = it }
        val stop = async { app.recording.stop() }
        runCurrent()
        assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.SAVING)

        milestone.complete(Unit)
        pause.await()
        runCurrent()

        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        save.complete(Unit)
        assertThat(stop.await().isSuccess).isTrue()
        runCurrent()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(trails.savedWalks().single().endReason).isEqualTo(TrailWalkEndReason.ENDED)
    }

    @Test
    fun dismissingTheFailureOfARecordingThatNeverRanLeavesTheWalk() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        app.engine.locationFeed.startRegistrationResult = { LocationRegistrationResult.ProviderUnavailable() }
        app.recording.start()
        assertThat(app.recording.state.value.failure).isEqualTo(RecordingFailure.LocationUnavailable)
        runCurrent()
        assertThat(app.walk.sessionState.value.isRunning).isFalse()
        assertThat(app.walk.sessionState.value.permissionIssue).isEqualTo(TrailWalkPermissionIssue.LOCATION_UNAVAILABLE)
        app.engine.locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }

        app.recording.dismissFailure()
        runCurrent()

        assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(app.walk.sessionState.value.isRunning).isTrue()
        assertThat(app.walk.sessionState.value.permissionIssue).isNull()
        assertThat(app.isFollowing).isTrue()
        app.recording.discard()
        runCurrent()
        assertThat(app.isFollowing).isTrue()
    }

    @Test
    fun theWalkKeepsMakingProgressUntilTheRecordingActuallyRuns() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        val feed = app.engine.locationFeed
        feed.startRegistrationResult = {
            feed.startRegistrationResult = { LocationRegistrationResult.Registered }
            LocationRegistrationResult.ProviderUnavailable()
        }
        app.recording.start()
        runCurrent()
        assertThat(app.recording.state.value.failure).isEqualTo(RecordingFailure.LocationUnavailable)
        val draft = checkNotNull(app.recording.state.value.sessionId)
        assertThat(app.isFollowing).isTrue()

        app.recording.dismissFailure()
        runCurrent()
        val before = app.walk.progressState.value.metersLeft
        setOff(app, fixes = 2)
        assertThat(app.walk.progressState.value.metersLeft).isLessThan(before)
        assertThat(app.recording.state.value.sessionId).isEqualTo(draft)
        assertThat(app.recording.stats.value.pointCount).isEqualTo(0)

        assertThat(app.recording.resume(draft)).isNull()
        assertThatOnlyTheRecordingRuns(app)
    }

    @Test
    fun endingTheWalkBesideADraftReleasesGpsAndStillBlocksANewWalk() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        app.engine.locationFeed.startRegistrationResult = { LocationRegistrationResult.ProviderUnavailable() }
        app.recording.start()
        app.engine.locationFeed.startRegistrationResult = { LocationRegistrationResult.Registered }
        app.recording.dismissFailure()
        runCurrent()
        assertThat(app.isFollowing).isTrue()

        app.walk.endWalk()
        runCurrent()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
        assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
        assertThat(app.walk.startByHand(trail.id)).isFalse()
    }

    @Test
    fun aWalkTheStoreWillNotEndIsOverAllTheSameAndHearsNoFixOfTheRecordings() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        val lastHeardAt = app.engine.hikeClock.now().toEpochMilli()
        val metersWalked = walkedMeters
        trails.refusesEndings = true

        app.recording.start()
        runCurrent()
        val isShown = app.walk.sessionState.value.isWalkActive
        setOff(app, fixes = 4)
        assertThat(trails.savedWalks()).isEmpty()
        trails.refusesEndings = false
        setOff(app, fixes = 1)

        val walk = trails.savedWalks().single()
        assertThat(walk.endedAtEpochMillis).isEqualTo(lastHeardAt)
        assertThat(walk.furthestDistanceMeters).isLessThan(metersWalked)
        assertThat(isShown).isFalse()
        assertThatOnlyTheRecordingRuns(app)
    }

    @Test
    fun aWalkTheStoreWouldNotEndDoesNotComeBackAfterTheRecordingNorIsItWrittenOver() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        trails.refusesEndings = true
        app.startRecording()
        app.recording.discard()
        runCurrent()

        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(app.engine.serviceBridge.isRunning).isFalse()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
        assertThat(app.walk.startByHand(trail.id)).isFalse()

        trails.refusesEndings = false
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        assertThat(trails.savedWalks().single().hikeId).isEqualTo(trail.id)
        assertThat(app.isFollowing).isTrue()
    }

    /** As when Android starts the service again with no screen, where nothing may ask the network. */
    @Test
    fun aWalkFoundOnDiskBesideARecordingIsNotGuidedWhenTheStoreWillNotEndIt() {
        val journal = tempFolder.newFolder()
        inApp(journal) { app -> app.startRecording() }
        val walk = PausedWalkFixture(clock).record
        trails.seedOpenWalk(walk.resumedAt(walk.lastStoredAtEpochMillis))
        trails.refusesEndings = true
        val junctions = CountedJunctions()

        inApp(journal, junctions) { app ->
            junctions.coverageRevisions.value += 1
            runCurrent()

            assertThat(junctions.networkReads).isEqualTo(0)
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        }
    }

    /** The recording is not settled yet when the walk hears of it, and its first fix is next in line. */
    @Test
    fun aFixThatComesBeforeWordOfTheRecordingIsNotTheWalks() = inApp { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        val milestone = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        setOff(app, until = { trails.nextPersistGate == null })
        val lastHeardAt = app.engine.hikeClock.now().toEpochMilli()
        val service = CompletableDeferred<Unit>()
        app.engine.serviceBridge.onEnsureStarted = { service.await() }
        launch { app.recording.start() }
        runCurrent()
        assertThat(app.recording.state.value.hasRun).isFalse()
        service.complete(Unit)
        runCurrent()
        setOff(app, fixes = 1)

        milestone.complete(Unit)

        assertThatOnlyTheRecordingRuns(app)
        assertThat(trails.savedWalks().single().endedAtEpochMillis).isEqualTo(lastHeardAt)
    }

    @Test
    fun aRecordingThatNeverRanDoesNotEndTheWalkAtTheNextLaunchEither() {
        val journal = tempFolder.newFolder()
        inApp(journal) { app ->
            assertThat(app.walk.startByHand(trail.id)).isTrue()
            setOff(app)
            app.engine.locationFeed.startRegistrationResult = { LocationRegistrationResult.ProviderUnavailable() }
            app.recording.start()
            assertThat(app.recording.state.value.failure).isEqualTo(RecordingFailure.LocationUnavailable)
        }

        val junctions = CountedJunctions()
        inApp(journal, junctions) { app ->
            junctions.coverageRevisions.value += 1
            runCurrent()
            assertThat(junctions.networkReads).isEqualTo(0)
            assertThat(app.walk.sessionState.value.usesPhoneDataOnly).isTrue()
            assertThat(app.recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
            assertThat(app.isFollowing).isTrue()
            app.recording.discard()
            runCurrent()
            assertThat(app.isFollowing).isTrue()
        }
    }

    /** A walk can begin, and give way, before the launch has looked for one the last process left. */
    @Test
    fun aWalkTheStoreWouldNotEndIsNotTakenForOneAnEarlierProcessLeft() = inApp(looksForWalk = false) { app ->
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        trails.refusesEndings = true
        app.startRecording()
        app.recording.discard()
        runCurrent()

        app.walk.restoreAtLaunch()

        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        trails.refusesEndings = false
        app.walk.onAppForegrounded()
        runCurrent()
        assertThat(trails.savedWalks()).hasSize(1)
        assertThat(trails.getOpenWalksInProgress().getOrThrow()).isEmpty()
    }

    private suspend fun TestScope.assertThatOnlyTheRecordingRuns(app: HikeReminderLaunch) {
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.engine.serviceBridge.isRunning).isTrue()
        assertThat(app.engine.locationFeed.activeProfile.value).isNotNull()
        val walk = app.walk.sessionState.value
        assertThat(walk.isWalkActive).isFalse()
        assertThat(walk.isConfirmingArrival).isFalse()
        assertThat(walk.startNotice).isNull()
        assertThat(trails.getOpenWalksInProgress().getOrThrow()).isEmpty()
        val shown = app.engine.notificationPoster.showing?.extras?.getCharSequence(Notification.EXTRA_TITLE)
        assertThat(shown).isEqualTo(app.recording.state.value.draftTitle)
        assertThat(app.engine.reminderController.isWatchingPausedWalk).isFalse()
        assertThat(app.engine.reminderNotifier.postedKinds).containsNoneOf(
            HikeReminderKind.RESUME_WALK,
            HikeReminderKind.LEFT_THE_TRAIL
        )
        // And it goes on so, with every fix that both engines hear.
        setOff(app, fixes = 3)
        assertThat(app.recording.stats.value.pointCount).isGreaterThan(0)
        assertThat(app.walk.sessionState.value.phase).isNotEqualTo(TrailWalkPhase.FOLLOWING)
        assertThat(app.engine.serviceBridge.isRunning).isTrue()
    }

    /** Walks along the trail, until there is what the test waits [until] or [fixes] were heard. */
    private suspend fun TestScope.setOff(
        app: HikeReminderLaunch,
        fixes: Int = 8,
        until: suspend () -> Boolean = { false }
    ) {
        val line = checkNotNull(RouteProfile.from(trail.route))
        repeat(fixes) {
            clock.advanceBy(Duration.ofSeconds(30))
            val place = checkNotNull(line.coordinateAt(walkedMeters))
            walkedMeters += 40.0
            app.engine.locationFeed.emitFix(
                LocationFix(
                    latitude = place.latitude,
                    longitude = place.longitude,
                    timestampEpochMillis = app.engine.hikeClock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 4.0,
                    speedMps = 1.3,
                    elapsedRealtimeMillis = clock.monotonicMillis()
                )
            )
            runCurrent()
            if (until()) return
        }
    }

    private var walkedMeters = 0.0

    /**
     * The process is ended whatever comes of [test]: a recording left running keeps the test's clock
     * going for ever, and a failure would never be told.
     */
    private fun inApp(
        journalDir: File = tempFolder.newFolder(),
        junctions: CountedJunctions = CountedJunctions(),
        looksForWalk: Boolean = true,
        test: suspend TestScope.(HikeReminderLaunch) -> Unit
    ) = runTest {
        val app = HikeReminderLaunch(
            dispatcher = StandardTestDispatcher(testScheduler),
            journalDir = journalDir,
            clock = clock,
            library = trails,
            recordings = recordings,
            walkSettings = UserSettings(junctionWarningsEnabled = true),
            junctionProvider = junctions
        )
        try {
            app.recording.recoverOpenSession()
            if (looksForWalk) app.walk.restoreAtLaunch()
            test(app)
        } finally {
            app.end()
        }
    }

    private class CountedJunctions : TrailJunctionProvider {
        override val coverageRevisions = MutableStateFlow(0L)
        var networkReads = 0
            private set

        override suspend fun junctionsAlong(profile: RouteProfile, earlier: List<TrailJunction>): TrailJunctionRead {
            networkReads += 1
            return TrailJunctionRead(emptyList())
        }
    }
}
