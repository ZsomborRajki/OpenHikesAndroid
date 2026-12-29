package app.openhikes.core.data

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkRecord
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrailRouteCommitsTest {
    private val id = HikeId("trail")
    private val line = listOf(RouteCoordinate(44.0, 7.0), RouteCoordinate(44.1, 7.1))
    private val revision = TrailWalkRecord.routeRevision(line)
    private val reversed = TrailWalkRecord.routeRevision(line.reversed())
    private val commits = TrailRouteCommits()

    @Test
    fun recordingReturnsTheGenerationItInsertedEvenIfRestoredBeforeTheReplyIsRead() = runTest {
        commits.write(id, removed = { it }) { true }
        val finish = CompletableDeferred<Unit>()
        val recording = async(start = CoroutineStart.UNDISPATCHED) {
            commits.writeRecording(id, route = { line }) { generation ->
                finish.await()
                generation
            }
        }
        val restored = async(start = CoroutineStart.UNDISPATCHED) {
            commits.write(id, removed = { it }) { true }
            commits.write(id, route = { line }) { true }
        }
        finish.complete(Unit)
        restored.await()
        assertThat(recording.await()).isEqualTo(1L)
        assertThat(commits.generation(id)).isEqualTo(2L)
    }

    @Test
    fun onlyTheLatestPublishedLineCanConfirmAnArrival() = runTest {
        assertThat(commits.matches(id, revision)).isFalse()
        commits.write(id, route = { line }) { true }
        assertThat(commits.matches(id, revision)).isTrue()
        assertThat(commits.matches(id, reversed)).isFalse()
        commits.write(id, removed = { it }) { true }
        assertThat(commits.matches(id, revision)).isFalse()
    }

    @Test
    fun aRestoreWaitsForLocalDeletionAndOnlyReinsertionChangesGeneration() = runTest {
        val original = commits.generation(id)
        val cleaned = CompletableDeferred<Unit>()
        val deleting = launch(start = CoroutineStart.UNDISPATCHED) {
            commits.write<Boolean>(id, removed = { it }, afterRemoval = { cleaned.await() }) { true }
        }
        var inserting = false
        val restoring = launch(start = CoroutineStart.UNDISPATCHED) {
            commits.write(id, route = { line }) { inserting = true }
        }
        assertThat(commits.generation(id)).isNull()
        assertThat(inserting).isFalse()
        cleaned.complete(Unit)
        deleting.join()
        restoring.join()
        val restored = checkNotNull(commits.generation(id))
        assertThat(restored).isNotEqualTo(original)
        commits.write(id, route = { line.reversed() }) { true }
        assertThat(commits.generation(id)).isEqualTo(restored)
        commits.write(id, removed = { it }) { true }
        assertThat(commits.generation(id)).isNull()
        commits.write(id, route = { line }) { true }
        assertThat(commits.generation(id)).isNotEqualTo(restored)
    }

    @Test
    fun cancellingAQueuedEditDoesNotStartItWhenTheWriterBecomesAvailable() = runTest {
        val finish = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            commits.write(id, route = { line }) { finish.await() }
        }
        var started = false
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            commits.write(id, route = { line.reversed() }) { started = true }
        }
        pending.cancelAndJoin()
        finish.complete(Unit)
        first.join()
        assertThat(started).isFalse()
        assertThat(commits.mayStart(id, revision)).isTrue()
        assertThat(commits.mayStart(id, reversed)).isFalse()
    }

    @Test
    fun anUnfinishedEditOnlyHoldsOffAFirstCheckpointForItsOwnHike() = runTest {
        val writing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val edit = async {
            commits.write(id, route = { line }) {
                writing.complete(Unit)
                finish.await()
            }
        }
        writing.await()
        assertThat(commits.mayStart(id, revision)).isFalse()
        assertThat(commits.mayStart(id, reversed)).isFalse()
        assertThat(commits.mayStart(HikeId("neighbour"), reversed)).isTrue()
        finish.complete(Unit)
        edit.await()
        assertThat(commits.mayStart(id, revision)).isTrue()
        assertThat(commits.mayStart(id, reversed)).isFalse()
    }

    @Test
    fun rolledBackAndRefusedWritesLeaveTheLastCommittedLineAuthoritative() = runTest {
        commits.write(id, route = { line }) { true }
        val error = IOException("Commit refused")
        val failed = runCatching { commits.write<Boolean>(id, route = { line.reversed() }) { throw error } }
        assertThat(failed.exceptionOrNull()).isSameInstanceAs(error)
        commits.write(id, route = { null }) { false }
        commits.write(id, removed = { it }) { false }
        assertThat(commits.mayStart(id, revision)).isTrue()
        assertThat(commits.mayStart(id, reversed)).isFalse()
        commits.write(id, route = { line.reversed() }) { true }
        assertThat(commits.superseded(id, revision)).isTrue()
        assertThat(commits.mayStart(id, reversed)).isTrue()
    }

    @Test
    fun deletionAlsoVetoesLegacyCheckpointsWithoutARevision() = runTest {
        assertThat(commits.mayStart(id, null)).isTrue()
        commits.write(id, removed = { it }) { true }
        assertThat(commits.mayStart(id, null)).isFalse()
        assertThat(commits.superseded(id, revision)).isTrue()
        commits.write(id, route = { line }) { true }
        assertThat(commits.mayStart(id, null)).isTrue()
        assertThat(commits.mayStart(id, reversed)).isFalse()
    }
}
