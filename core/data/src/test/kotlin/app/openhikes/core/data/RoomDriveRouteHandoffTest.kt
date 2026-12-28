package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveRouteHandoffTest : RoomDriveFixture() {
    @Test
    fun aRestoreWhileDriveEffectsWaitKeepsItsNewCheckpoint() = runTest {
        val (first, second) = paired()
        val repo = createTestLibrary(
            second.db.portable,
            second.db.local,
            TestClock(),
            StandardTestDispatcher(testScheduler),
            second.routeCommits
        )
        val id = HikeId(trail.id)
        val rows = trail.toRestoredRows(emptyMap())
        val revision = TrailWalkRecord.routeRevision(rows.route)
        val started = TrailWalkRecord(id.value, 11L, routeDistanceMeters = 400.0, routeRevision = revision)
        first.hikes.deleteHikeById(id.value)
        first.sync()
        second.afterPortableChange = {
            second.routeCommits.insertRoute(second.db.portable, id, rows.route) {
                second.hikes.insertHikeWithRoute(rows.hike, rows.routeChunks)
                true
            }
            repo.saveWalkInProgress(id, started) { true }.getOrThrow()
        }
        second.sync()
        assertThat(repo.getOpenWalksInProgress().getOrThrow()).containsExactly(started)
        assertThat(second.forgotten).isEmpty()
        assertThat(second.deleted).isEmpty()
        assertThat(second.stoppedLinks).containsExactly(id)
    }

    @Test
    fun disconnectWhileAnotherHikeOwnsTheWriterLeavesTheDownloadUnapplied() = runTest {
        val device = phone()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val waiting = CompletableDeferred<Unit>()
        val hooks = DriveWalks(
            isActive = { false },
            onDeleted = {},
            onRerouted = { _, _ -> },
            commitFollow = { _, _, commit ->
                waiting.complete(Unit)
                commit()
            }
        )
        val library = DriveLibrary(
            device.db,
            codec,
            device,
            hooks,
            device.changes,
            dispatcher,
            dispatcher,
            device.routeCommits
        )
        val before = library.read(trail.id)
        val release = CompletableDeferred<Unit>()
        val editor = launch(start = CoroutineStart.UNDISPATCHED) {
            device.routeCommits.write(HikeId("another")) { release.await() }
        }
        val download = launch { library.apply(before, trail, "first") { "first receipt" } }
        waiting.await()
        download.cancel()
        release.complete(Unit)
        editor.join()
        download.join()

        assertThat(device.read()).isNull()
        assertThat(device.db.portable.hikeRevisionDao().get(trail.id)).isNull()
        library.apply(before, trail, "retry") { "retry receipt" }
        assertThat(device.read()?.route).isEqualTo(trail.route)
    }

    @Test
    fun disconnectAfterCommittingRouteAndFollowStillFinishesRouteEffects() = runTest {
        val device = phone()
        device.seed()
        val io = StandardTestDispatcher(testScheduler, "Drive")
        val engine = StandardTestDispatcher(testScheduler, "Walk")
        val committed = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val released = mutableListOf<List<RouteCoordinate>>()
        val effects = object : DriveLibraryEffects by device {
            override suspend fun rerouted(id: HikeId, route: List<RouteCoordinate>) {
                released.add(route)
            }
        }
        val controller = DriveWalks(
            isActive = { false },
            onDeleted = {},
            onRerouted = { _, route -> device.reroutes.add(route) },
            commitFollow = { _, enabled, commit ->
                // The walk engine applies Follow before switching back to Drive's dispatcher.
                withContext(engine) {
                    val stored = commit()
                    withContext(NonCancellable) {
                        if (stored) device.follow.add(enabled)
                        committed.complete(Unit)
                        resume.await()
                    }
                    stored
                }
            }
        )
        val library = DriveLibrary(device.db, codec, effects, controller, device.changes, io, io, device.routeCommits)
        val before = library.read(trail.id)
        val changed = trail.copy(
            route = trail.route + ArchivedRoutePoint(43.5, 17.6, 24.0, 9000L),
            autoFollowEnabled = !trail.autoFollowEnabled
        )
        val rows = changed.toRestoredRows(emptyMap())
        val download = launch(io) { library.apply(before, changed, "new") { "receipt" } }
        committed.await()
        download.cancel()
        resume.complete(Unit)
        download.join()

        assertThat(download.isCancelled).isTrue()
        assertThat(device.read()?.route).isEqualTo(changed.route)
        assertThat(device.db.portable.hikeRevisionDao().get(trail.id)?.appliedRevision).isEqualTo("receipt")
        assertThat(device.follow).containsExactly(changed.autoFollowEnabled)
        assertThat(device.reroutes).containsExactly(rows.route)
        assertThat(released).containsExactly(rows.route)
        assertThat(device.local.getByHikeId(trail.id)?.elevationRouteRevision)
            .isEqualTo(rows.localState.elevationRouteRevision)
    }

    @Test
    fun aDisconnectAfterTheDeletionLandsStillRetiresTheTrail() = runTest {
        val (first, second) = paired()
        val id = HikeId(trail.id)
        first.hikes.deleteHikeById(id.value)
        first.sync()
        second.afterPortableChange = { throw CancellationException("Disconnected") }

        assertThat(runCatching { second.sync() }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        assertThat(second.read()).isNull()
        assertThat(second.stoppedLinks).containsExactly(id)
        assertThat(second.forgotten).containsExactly(id)
        assertThat(second.deleted).containsExactly(id)
    }

    @Test
    fun cancellationBetweenThePortableCommitAndItsReplyCannotAdmitTheOldLine() = runTest {
        val device = phone()
        device.seed()
        val repo = createTestLibrary(
            device.db.portable,
            device.db.local,
            TestClock(),
            StandardTestDispatcher(testScheduler),
            device.routeCommits
        )
        val id = HikeId(trail.id)
        val changed = trail.copy(route = trail.route + ArchivedRoutePoint(43.5, 17.6, 24.0, 9000L))
        val rows = changed.toRestoredRows(emptyMap())
        val original = TrailWalkRecord.routeRevision(trail.route.map(ArchivedRoutePoint::toRouteCoordinate))
        val incoming = changed.route.map(ArchivedRoutePoint::toRouteCoordinate)
        val start = TrailWalkRecord(id.value, 11L, routeDistanceMeters = 400.0, routeRevision = original)
        val committed = CompletableDeferred<Unit>()
        val resumeCaller = CompletableDeferred<Unit>()
        val editor = launch {
            device.routeCommits.write(id, route = { incoming }) {
                device.db.portable.withTransaction {
                    device.hikes.replaceHikeWithRoute(rows.hike, rows.routeChunks)
                }
                // Room has finished the transaction. Its caller has yet to receive the result.
                committed.complete(Unit)
                resumeCaller.await()
            }
        }

        committed.await()
        editor.cancel()
        resumeCaller.complete(Unit)
        editor.join()
        assertThat(editor.isCancelled).isTrue()
        assertThat(device.read()?.route).isEqualTo(changed.route)
        assertThat(repo.saveWalkInProgress(id, start) { true }.isFailure).isTrue()
        assertThat(repo.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(repo.isRouteSuperseded(id, original)).isTrue()
        val current = start.copy(routeRevision = TrailWalkRecord.routeRevision(incoming))
        assertThat(repo.saveWalkInProgress(id, current) { true }.isSuccess).isTrue()
    }

    @Test
    fun aLocalEditCanLandBeforeDriveNotifiesTheWalkOfTheEarlierEdit() = runTest {
        val (first, second) = paired()
        val repo = createTestLibrary(
            second.db.portable,
            second.db.local,
            TestClock(),
            StandardTestDispatcher(testScheduler),
            second.routeCommits
        )
        val id = HikeId(trail.id)
        val changed = trail.copy(route = trail.route + ArchivedRoutePoint(43.5, 17.6, 24.0, 9000L))
        val rows = changed.toRestoredRows(emptyMap())
        first.hikes.replaceHikeWithRoute(rows.hike, rows.routeChunks)
        first.sync()
        val original = TrailWalkRecord.routeRevision(trail.route.map(ArchivedRoutePoint::toRouteCoordinate))
        val incoming = changed.route.map(ArchivedRoutePoint::toRouteCoordinate)
        val updated = TrailWalkRecord.routeRevision(incoming)
        val edit = trimmedEdit(incoming, endIndex = 1)
        val start = TrailWalkRecord(id.value, 11L, routeDistanceMeters = 400.0, routeRevision = original)
        second.afterPortableChange = {
            assertThat(second.reroutes).isEmpty()
            assertThat(repo.isRouteSuperseded(id, original)).isTrue()
            assertThat(repo.isRouteSuperseded(id, updated)).isFalse()
            assertThat(repo.saveWalkInProgress(id, start) { true }.isFailure).isTrue()
            assertThat(repo.getOpenWalksInProgress().getOrThrow()).isEmpty()
            assertThat(repo.applyRouteEdit(id, incoming, edit)).isEqualTo(RouteEditOutcome.Saved(edit.route))
        }
        second.sync()
        assertThat(second.reroutes).isEmpty()
        assertThat(repo.isRouteSuperseded(id, updated)).isTrue()
        assertThat(repo.isRouteSuperseded(id, edit.revision)).isFalse()
        assertThat(repo.saveWalkInProgress(id, start.copy(routeRevision = edit.revision)) { true }.isSuccess).isTrue()
        repo.saveWalkInProgress(id, null).getOrThrow()
        assertThat(repo.revertRouteEdit(id, edit.route)).isEqualTo(RouteEditOutcome.Saved(incoming))
        assertThat(repo.isRouteSuperseded(id, edit.revision)).isTrue()
        assertThat(repo.isRouteSuperseded(id, updated)).isFalse()
        repo.deleteHike(id).getOrThrow()
        assertThat(repo.saveWalkInProgress(id, start.copy(routeRevision = updated)) { true }.isFailure).isTrue()
        assertThat(second.local.getByHikeId(id.value)).isNull()
        assertThat(repo.isRouteSuperseded(id, updated)).isTrue()
    }

    @Test
    fun aDriveDeletionVetoesArrivalBeforeCleanupAndOnlyTheRestoredLineCanStart() = runTest {
        val (first, second) = paired()
        val repo = createTestLibrary(
            second.db.portable,
            second.db.local,
            TestClock(),
            StandardTestDispatcher(testScheduler),
            second.routeCommits
        )
        val id = HikeId(trail.id)
        val old = TrailWalkRecord.routeRevision(trail.route.map(ArchivedRoutePoint::toRouteCoordinate))
        val arrival = TrailWalkRecord(id.value, 11L, routeDistanceMeters = 400.0, routeRevision = old)
        first.hikes.deleteHikeById(id.value)
        first.sync()
        second.afterPortableChange = {
            assertThat(second.forgotten).isEmpty()
            assertThat(second.read()).isNull()
            assertThat(repo.saveWalkInProgress(id, arrival) { true }.isFailure).isTrue()
            assertThat(repo.isRouteSuperseded(id, old)).isTrue()
        }
        second.sync()
        assertThat(second.forgotten).containsExactly(id)
        val restored = trail.copy(route = trail.route.take(2))
        first.seed(restored)
        first.sync()
        second.sync()
        val current = TrailWalkRecord.routeRevision(restored.route.map(ArchivedRoutePoint::toRouteCoordinate))
        assertThat(repo.isRouteSuperseded(id, old)).isTrue()
        assertThat(repo.saveWalkInProgress(id, arrival.copy(routeRevision = current)) { true }.isSuccess).isTrue()
    }
}
