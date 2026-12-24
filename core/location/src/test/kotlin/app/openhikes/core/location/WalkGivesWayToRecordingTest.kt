package app.openhikes.core.location

import android.app.Notification
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
    fun aWalkTheStoreWouldNotLetGoOfEndsWithTheNextFix() = inApp { app ->
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val startHike = async { app.walk.startByHand(trail.id) }
        runCurrent()
        launch { app.recording.start() }
        runCurrent()
        trails.nextClearFailure = IllegalStateException("Disk full")
        trails.nextFinishFailure = IllegalStateException("Disk full")

        checkpoint.complete(Unit)
        assertThat(startHike.await()).isFalse()
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.engine.serviceBridge.isRunning).isTrue()
        setOff(app, fixes = 1)

        assertThatOnlyTheRecordingRuns(app)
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
    private fun inApp(journalDir: File = tempFolder.newFolder(), test: suspend TestScope.(HikeReminderLaunch) -> Unit) =
        runTest {
            val app = HikeReminderLaunch(
                dispatcher = StandardTestDispatcher(testScheduler),
                journalDir = journalDir,
                clock = clock,
                library = trails,
                recordings = recordings
            )
            try {
                app.openShell()
                test(app)
            } finally {
                app.end()
            }
        }
}
