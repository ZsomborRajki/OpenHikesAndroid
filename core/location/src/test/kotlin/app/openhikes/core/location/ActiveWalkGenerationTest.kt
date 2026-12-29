package app.openhikes.core.location

import app.openhikes.core.model.TrailWalkCoverage
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class ActiveWalkGenerationTest : ForegroundHikeFixture() {
    @Test
    fun aFixCannotPutTheDeletedCheckpointBackBeforeTheCallback() = inDetail { app, busy ->
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        restoreBeforeCallback(app, busy)
        clock.advanceBy(Duration.ofMinutes(1))
        emitPoint(app, 1)
        assertThat(library.openWalk(hike.id)).isNull()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()

        app.walk.attachForegroundHike(hike, profile)
        runCurrent()
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        val replacement = checkNotNull(library.openWalk(hike.id))
        busy.release()
        runCurrent()
        assertThat(library.openWalk(hike.id)).isEqualTo(replacement)
        assertThat(app.isFollowing).isTrue()
    }

    @Test
    fun aPauseAlreadyWaitingForStorageCannotReplaceTheRestoredCheckpoint() = inDetail { app, busy ->
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        val gate = CompletableDeferred<Unit>()
        library.nextPersistGate = gate
        val pause = async { app.walk.pause() }
        runCurrent()
        assertThat(library.nextPersistGate).isNull()
        restoreBeforeCallback(app, busy)
        val replacement = PausedWalkFixture(clock).record
        library.seedOpenWalk(replacement)
        gate.complete(Unit)
        assertThat(pause.await()).isFalse()
        assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        busy.release()
        runCurrent()
        assertThat(library.openWalk(hike.id)).isEqualTo(replacement)
    }

    @Test
    fun endingTheDeletedWalkCannotAddHistoryToAnIdenticalRestore() {
        val record = PausedWalkFixture(clock).record.copy(
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(320.0)
        )
        library.seedOpenWalk(record)
        inDetail { app, busy ->
            assertThat(app.walk.sessionState.value.isWalkActive).isTrue()
            restoreBeforeCallback(app, busy)
            val end = app.walk.endWalk()
            assertThat(library.savedWalks()).isEmpty()
            assertThat(end).isEqualTo(TrailWalkEnd.Stale)
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
        }
    }

    @Test
    fun aCheckpointReadBeforeDeletionDoesNotRecoverOnTheRestoredLine() = runTest {
        library.seedOpenWalk(PausedWalkFixture(clock).record)
        val reply = CompletableDeferred<Unit>()
        library.walkReplies.add(reply)
        val app = HikeReminderLaunch(StandardTestDispatcher(testScheduler), tempFolder.newFolder(), clock, library)
        try {
            val launch = async { app.walk.restoreAtLaunch() }
            runCurrent()
            assertThat(library.walkReplies).isEmpty()
            library.replaceHikes(emptyList())
            library.restoreHike(hike)
            reply.complete(Unit)
            launch.await()
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
            assertThat(library.openWalk(hike.id)).isNull()
        } finally {
            app.end()
        }
    }

    private fun restoreBeforeCallback(app: HikeReminderLaunch, busy: HoldingDispatcher) {
        library.replaceHikes(emptyList())
        busy.isHolding = true
        app.walk.onHikeDeleted(hike.id)
        busy.isHolding = false
        library.restoreHike(hike)
    }
}
