package app.openhikes.core.location

import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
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
 * A recording outranks following a trail from the tap on Record, not only once it shows: no walk
 * begins beside one whose start is still under way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WalkBesidePendingRecordingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val trail = PausedWalkFixture(clock).hike
    private val recordings = LocalFakeHikeRepository()
    private val trails = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(trail))
    private val draft = CompletableDeferred<Unit>().also { recordings.createDraftGate = it }

    @Test
    fun startHikeWhileTheRecordingStartsBeginsNoWalk() = runTest {
        val app = launchWithAPendingRecording()

        assertThat(app.walk.startByHand(trail.id)).isFalse()

        draft.complete(Unit)
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        app.end()
    }

    @Test
    fun reachingTheArmedTrailWhileTheRecordingStartsConfirmsNoArrival() = runTest {
        val app = launchWithAPendingRecording()

        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.NOT_STARTED)

        draft.complete(Unit)
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.walk.sessionState.value.isConfirmingArrival).isFalse()
        app.end()
    }

    @Test
    fun onceTheRecordingCameToNothingTheTrailCanBeStarted() = runTest {
        recordings.failingDraftClaims = 1
        val app = launchWithAPendingRecording()
        draft.complete(Unit)
        runCurrent()
        assertThat(app.recording.state.value.isActive).isFalse()

        assertThat(app.walk.startByHand(trail.id)).isTrue()
        assertThat(app.isFollowing).isTrue()
        app.end()
    }

    @Test
    fun aRecordingAskedForWhileStartHikeIsStoringItsWalkComesFirst() = runTest {
        val app = launchApp()
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val startHike = async { app.walk.startByHand(trail.id) }
        runCurrent()
        recordAndGoBack(app)

        checkpoint.complete(Unit)

        assertThat(startHike.await()).isFalse()
        assertThatOnlyTheRecordingRuns(app)
        app.end()
    }

    @Test
    fun aRecordingAskedForWhileTheWalkOfAnArrivalIsStoredComesFirst() = runTest {
        val app = launchApp()
        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.CONFIRMING)
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        setOffUntilTheWalkIsBeingStored(app)
        recordAndGoBack(app)

        checkpoint.complete(Unit)

        assertThatOnlyTheRecordingRuns(app)
        app.end()
    }

    private suspend fun TestScope.assertThatOnlyTheRecordingRuns(app: HikeReminderLaunch) {
        draft.complete(Unit)
        runCurrent()
        assertThat(app.recording.state.value.isRunning).isTrue()
        assertThat(app.engine.serviceBridge.isRunning).isTrue()
        assertThat(app.engine.locationFeed.activeProfile.value).isNotNull()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(trails.getOpenWalksInProgress().getOrThrow()).isEmpty()
    }

    private suspend fun TestScope.setOffUntilTheWalkIsBeingStored(app: HikeReminderLaunch) {
        val line = checkNotNull(RouteProfile.from(trail.route))
        for (meters in 0..200 step 40) {
            clock.advanceBy(Duration.ofSeconds(30))
            val place = checkNotNull(line.coordinateAt(meters.toDouble()))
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
            if (trails.nextPersistGate == null) return
        }
        error("The walk never started")
    }

    private suspend fun TestScope.launchWithAPendingRecording(): HikeReminderLaunch =
        launchApp().also { recordAndGoBack(it) }

    private suspend fun TestScope.launchApp() = HikeReminderLaunch(
        dispatcher = StandardTestDispatcher(testScheduler),
        journalDir = tempFolder.newFolder(),
        clock = clock,
        library = trails,
        recordings = recordings
    ).also { it.openShell() }

    /** Record, then straight Back while the recording's draft is being made. */
    private fun TestScope.recordAndGoBack(app: HikeReminderLaunch) {
        val screen = launch { app.recording.start() }
        runCurrent()
        screen.cancel()
        runCurrent()
    }
}
