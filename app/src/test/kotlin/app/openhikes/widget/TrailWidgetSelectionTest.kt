package app.openhikes.widget

import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailWidgetSelectionTest {
    @Test
    fun deletingThePreviousSelectionAfterTheNewWriteLeavesTheNewSnapshotAlone() = runTest {
        pruneDuringSelection(writeFirst = true)
    }

    @Test
    fun deletingThePreviousSelectionBeforeTheNewWriteKeepsThePendingSelection() = runTest {
        pruneDuringSelection(writeFirst = false)
    }

    private suspend fun TestScope.pruneDuringSelection(writeFirst: Boolean) {
        val previous = widgetHike("previous", "Previous Ridge")
        val next = previous.copy(id = HikeId("next"), title = "Next trail")
        val store = FakeWidgetSnapshotStore()
        val clearing = CompletableDeferred<Unit>()
        val resumeWrite = CompletableDeferred<Unit>()
        val resumeClear = CompletableDeferred<Unit>()
        val harness = createWidgetHarness(
            repository = FakeHikeRepository(listOf(previous, next)),
            installedWidgetPins = { emptySet() },
            snapshotStore = store,
            coordinatorStore = object : WidgetSnapshotStore by store {
                override suspend fun clearSelectedTrail(expectedHikeId: HikeId?): Boolean {
                    clearing.complete(Unit)
                    resumeClear.await()
                    return store.clearSelectedTrail(expectedHikeId)
                }

                override suspend fun updateSelectedTrail(
                    transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?
                ): Boolean {
                    if (clearing.isCompleted) resumeWrite.await()
                    return store.updateSelectedTrail(transform)
                }
            }
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(previous.id)
        runCurrent()
        assertThat(store.loadSelectedTrail()?.hikeId).isEqualTo(previous.id)

        harness.repository.deleteHike(previous.id)
        runCurrent()
        assertThat(clearing.isCompleted).isTrue()
        harness.coordinator.onHikeSelected(next.id)
        if (writeFirst) {
            resumeWrite.complete(Unit)
            runCurrent()
            assertThat(store.loadSelectedTrail()?.hikeId).isEqualTo(next.id)
            resumeClear.complete(Unit)
        } else {
            resumeClear.complete(Unit)
            runCurrent()
            assertThat(store.loadSelectedTrail()).isNull()
            resumeWrite.complete(Unit)
        }
        runCurrent()
        assertThat(store.loadSelectedTrail()?.hikeId).isEqualTo(next.id)

        harness.repository.renameHike(next.id, "Still selected")
        runCurrent()
        assertThat(store.loadSelectedTrail()?.title).isEqualTo("Still selected")
        harness.repository.deleteHike(next.id)
        runCurrent()
        assertThat(store.loadSelectedTrail()).isNull()
    }
}
