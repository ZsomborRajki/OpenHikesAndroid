package app.openhikes.core.location

import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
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
 * A walk asked to start, pause, end, or come back by a screen that closes once the store has done it
 * and before it has said so. What the app shows and runs is then what is on disk, now and at the
 * next launch: a start taken back leaves nothing at all, and anything else is carried through.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WalkAskedOfAClosedScreenTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val trail = PausedWalkFixture(clock).hike
    private val trails = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(trail))
    private var walkedMeters = 0.0

    @Test
    fun aCanceledStartIsNotFollowedAtTheNextLaunchNorKept() {
        inApp { app ->
            closedWhileStored { app.walk.startByHand(trail.id) }

            assertThatNothingIsLeft(app)
            assertThat(app.engine.serviceBridge.ensureStartedCount).isEqualTo(0)
            assertThat(app.engine.notificationPoster.posted).isEmpty()
        }

        inApp { nextLaunch ->
            assertThatNothingIsLeft(nextLaunch)
            assertThat(nextLaunch.engine.notificationPoster.posted).isEmpty()
        }
    }

    /** Days later the leftover of a canceled start would be a walk left abandoned. */
    @Test
    fun aCanceledStartIsNotAnAbandonedWalkEither() {
        inApp { app -> closedWhileStored { app.walk.startByHand(trail.id) } }
        clock.advanceBy(Duration.ofMillis(TrailWalkPolicy.ABANDON_AFTER_MILLIS * 2))

        inApp { nextLaunch -> assertThatNothingIsLeft(nextLaunch) }
    }

    @Test
    fun theStartAskedForRightAfterACanceledOneIsFollowed() = inApp { app ->
        val reply = heldReply()
        val closed = launch { app.walk.startByHand(trail.id) }
        runCurrent()
        val next = async { app.walk.startByHand(trail.id) }
        closed.cancel()
        reply.complete(Unit)

        assertThat(next.await()).isTrue()

        assertThat(app.isFollowing).isTrue()
        assertThat(openWalkIds()).containsExactly(app.walk.sessionState.value.walkId)
    }

    @Test
    fun aCanceledStartInPlaceOfAnArrivalLetsGoOfItsServiceAndNotification() = inApp { app ->
        assertThat(app.walk.confirmArrival(trail)).isEqualTo(TrailArrivalStart.CONFIRMING)
        assertThat(app.engine.serviceBridge.isRunning).isTrue()

        closedWhileStored { app.walk.startByHand(trail.id) }

        assertThatNothingIsLeft(app)
    }

    /** As on a full phone. The walk is not shown for it, and its row goes as soon as there is room. */
    @Test
    fun aCanceledStartTheStoreWillNotTakeBackYetIsNotFollowedAndKeepsNoOtherFromStarting() = inApp { app ->
        trails.refusesEndings = true
        closedWhileStored { app.walk.startByHand(trail.id) }
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(app.engine.serviceBridge.isRunning).isFalse()
        assertThat(app.engine.notificationPoster.showing).isNull()

        trails.refusesEndings = false
        app.walk.onAppForegrounded()
        runCurrent()

        assertThatNothingIsLeft(app)
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        assertThat(app.isFollowing).isTrue()
    }

    @Test
    fun aLaterReadRestoresTheWalkAnEarlierReadCouldNotFind() {
        inApp { app -> startWalking(app) }
        val earlier = checkNotNull(trails.openWalk(trail.id)).durableWalkId
        trails.nextOpenWalksFailure = IllegalStateException("The database is locked")
        inApp { app ->
            assertThat(app.isFollowing).isFalse()
            trails.nextHistoryReadFailure = IllegalStateException("History is locked")
            app.walk.restoreAtLaunch()
            assertThat(app.isFollowing).isFalse()
            assertThat(openWalkIds()).containsExactly(earlier)
            app.walk.restoreAtLaunch()
            assertThat(app.isFollowing).isTrue()
            assertThat(app.walk.sessionState.value.walkId).isEqualTo(earlier)
        }
    }

    @Test
    fun aCanceledStartRestoresTheWalkALaunchCouldNotRead() {
        inApp { app -> startWalking(app) }
        val earlier = checkNotNull(trails.openWalk(trail.id)).durableWalkId

        trails.nextOpenWalksFailure = IllegalStateException("The database is locked")
        inApp { nextLaunch ->
            assertThat(nextLaunch.walk.sessionState.value.isWalkActive).isFalse()
            trails.nextOpenWalksFailure = IllegalStateException("Still locked")
            assertThat(nextLaunch.walk.startByHand(trail.id)).isFalse()
            assertThat(openWalkIds()).containsExactly(earlier)

            closedWhileStored { nextLaunch.walk.startByHand(trail.id) }

            assertThat(nextLaunch.walk.sessionState.value.walkId).isEqualTo(earlier)
            assertThat(openWalkIds()).containsExactly(earlier)
        }

        inApp { launchAfter ->
            assertThat(launchAfter.isFollowing).isTrue()
            assertThat(launchAfter.walk.sessionState.value.walkId).isEqualTo(earlier)
        }
    }

    @Test
    fun aPauseIsCarriedThrough() = inApp { app ->
        startWalking(app)

        closedWhileStored { app.walk.pause() }

        assertThat(app.walk.sessionState.value.phase).isEqualTo(TrailWalkPhase.PAUSED)
        assertThat(openWalkPhases()).containsExactly(TrailWalkPhase.PAUSED)
        assertThat(app.walk.resume()).isTrue()
        assertThat(app.isFollowing).isTrue()
    }

    @Test
    fun anEndIsCarriedThrough() = inApp { app ->
        val walk = startWalking(app)

        closedWhileStored { app.walk.endWalk(walk) }

        assertThat(trails.savedWalks().single().endReason).isEqualTo(TrailWalkEndReason.ENDED)
        assertThatNothingRuns(app)
        // Nor does the next fix put the walk back on disk.
        setOff(app)
        assertThat(openWalkIds()).isEmpty()
    }

    @Test
    fun aHandOverToARecordingIsCarriedThrough() = inApp { app ->
        val walk = startWalking(app)

        closedWhileStored { app.walk.handOffToRecording(walk) }

        assertThat(trails.savedWalks()).hasSize(1)
        assertThatNothingRuns(app)
    }

    /** The start that found the walk is over with its screen; the walk it found is over as well. */
    @Test
    fun aWalkFoundAbandonedByACanceledStartIsOver() = inApp { app ->
        startWalking(app)
        clock.advanceBy(Duration.ofMillis(TrailWalkPolicy.ABANDON_AFTER_MILLIS * 2))

        closedWhileStored { app.walk.startByHand(trail.id) }

        assertThat(trails.savedWalks().single().endReason).isEqualTo(TrailWalkEndReason.ABANDONED)
        assertThatNothingRuns(app)
    }

    @Test
    fun aScreenClosingBeforeTheEngineGetsItsTurnDoesNotCancelRecovery() {
        inApp { app -> startWalking(app) }

        inApp(looksForWalk = false) { app ->
            val screen = launch(start = CoroutineStart.UNDISPATCHED) { app.walk.restoreAtLaunch() }
            screen.cancel()
            runCurrent()

            assertThat(app.isFollowing).isTrue()
            assertThat(openWalkIds()).containsExactly(app.walk.sessionState.value.walkId)
        }
    }

    @Test
    fun aWalkALaunchWasBringingBackIsStillBroughtBack() {
        inApp { app -> startWalking(app) }

        inApp(looksForWalk = false) { nextLaunch ->
            closedWhileStored { nextLaunch.walk.restoreAtLaunch() }

            assertThat(nextLaunch.isFollowing).isTrue()
            assertThat(openWalkIds()).containsExactly(nextLaunch.walk.sessionState.value.walkId)
        }
    }

    /** The hike goes while the walk's first checkpoint is being written, which then puts its row back. */
    @Test
    fun aWalkWhoseHikeIsDeletedWhileItStartsLeavesNoRow() = inApp { app ->
        val checkpoint = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        val start = async { app.walk.startByHand(trail.id) }
        runCurrent()
        trails.replaceHikes(emptyList())
        app.walk.onHikeDeleted(trail.id)

        checkpoint.complete(Unit)
        start.await()
        runCurrent()

        assertThatNothingIsLeft(app)
    }

    /** The map would go on offering the deleted hike's walk for as long as the database is busy. */
    @Test
    fun theWalkOfADeletedHikeIsNotShownWhileItsRowIsStillToGo() = inApp { app ->
        startWalking(app)
        val busy = CompletableDeferred<Unit>().also { trails.nextPersistGate = it }
        trails.replaceHikes(emptyList())

        app.walk.onHikeDeleted(trail.id)
        runCurrent()

        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        assertThat(app.walk.sessionState.value.activeWalkKey).isNull()
        busy.complete(Unit)
        assertThatNothingIsLeft(app)
    }

    private suspend fun TestScope.assertThatNothingIsLeft(app: HikeReminderLaunch) {
        assertThatNothingRuns(app)
        assertThat(trails.savedWalks()).isEmpty()
        assertThat(app.walk.sessionState.value.lastEndedWalk).isNull()
    }

    private suspend fun TestScope.assertThatNothingRuns(app: HikeReminderLaunch) {
        runCurrent()
        assertThat(openWalkIds()).isEmpty()
        val session = app.walk.sessionState.value
        assertThat(session.isWalkActive).isFalse()
        assertThat(session.isConfirmingArrival).isFalse()
        assertThat(app.engine.serviceBridge.isRunning).isFalse()
        assertThat(app.engine.notificationPoster.showing).isNull()
        assertThat(app.engine.locationFeed.activeProfile.value).isNull()
        assertThat(app.engine.reminderController.isWatchingPausedWalk).isFalse()
    }

    private suspend fun openWalkIds(): List<String> =
        trails.getOpenWalksInProgress().getOrThrow().map { it.durableWalkId }

    private suspend fun openWalkPhases(): List<TrailWalkPhase> =
        trails.getOpenWalksInProgress().getOrThrow().map { it.phase }

    private fun heldReply(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { trails.walkReplies += it }

    /** Runs [ask] for a screen that closes once the store has done as it was told, and before it says so. */
    private fun TestScope.closedWhileStored(ask: suspend () -> Unit) {
        val reply = heldReply()
        val screen = launch { ask() }
        runCurrent()
        assertThat(trails.walkReplies).isEmpty()
        screen.cancel()
        reply.complete(Unit)
        runCurrent()
        assertThat(screen.isCancelled).isTrue()
    }

    private suspend fun TestScope.startWalking(app: HikeReminderLaunch): AskedWalkKey {
        assertThat(app.walk.startByHand(trail.id)).isTrue()
        setOff(app)
        return checkNotNull(app.walk.sessionState.value.activeWalkKey)
    }

    /** Walks far enough along the trail for a walk that ends to be kept. */
    private suspend fun TestScope.setOff(app: HikeReminderLaunch) {
        val line = checkNotNull(RouteProfile.from(trail.route))
        repeat(FIXES) {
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
        }
    }

    /** One process of the app, from its launch to its end; the next one finds what it left in [trails]. */
    private fun inApp(looksForWalk: Boolean = true, test: suspend TestScope.(HikeReminderLaunch) -> Unit) = runTest {
        val app = HikeReminderLaunch(
            dispatcher = StandardTestDispatcher(testScheduler),
            journalDir = tempFolder.newFolder(),
            clock = clock,
            library = trails
        )
        try {
            app.recording.recoverOpenSession()
            if (looksForWalk) app.walk.restoreAtLaunch()
            test(app)
        } finally {
            app.end()
        }
    }

    private companion object {
        const val FIXES = 8
    }
}
