package app.openhikes.widget

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.location.RecordingWidgetSync
import app.openhikes.core.location.TrailWalkWidgetSync
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeMinuteTicks
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import app.openhikes.core.testing.android.FakeWidgetUpdateDispatcher
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * [TrailWidgetSnapshotCoordinator]'s rule for pinned snapshots: a hike in the library that a placed
 * widget is pinned to has one, also after it was deleted and restored, and no other hike has.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RestoredHikeWidgetTest {
    private val startInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    /**
     * A library restore keeps a hike's id, and the widget kept naming it all along, so the widget
     * draws it again by itself. The restore brings back only the routes a widget draws or that are
     * open: a library of hundreds of hikes is not read for one widget.
     */
    @Test
    fun aRestoredHikeIsDrawnAgainByTheWidgetStillPinnedToItAndNoOtherHikeIsRead() = runTest {
        val hikeA = thumseeLoop()
        val hikeB = otherHike()
        val hikeC = otherHike().copy(id = HikeId("hike-c"), title = "Restored Without A Widget")
        val repository = FakeHikeRepository(listOf(hikeA, hikeB, hikeC))
        val reads = ReadNotingRepository(repository)
        val harness = createHarness(
            repository = repository,
            installedWidgetPins = { setOf(hikeA.id) },
            coordinatorRepository = reads
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()
        repository.deleteHike(hikeA.id)
        repository.deleteHike(hikeC.id)
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNull()
        val updatesWhileGone = harness.updateDispatcher.trailWidgetUpdateCount

        harness.clock.advanceBy(Duration.ofMinutes(5))
        val restored = hikeA.copy(title = "Thumsee As Backed Up")
        repository.restoreHikeForTest(hikeC)
        repository.restoreHikeForTest(restored)
        runCurrent()

        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id))
            .isEqualTo(SharedTrailSnapshot.fromHike(restored, harness.clock.nowEpochMillis()))
        assertThat(harness.snapshotStore.listPinnedHikeIds()).containsExactly(hikeA.id)
        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeB.id)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesWhileGone + 1)
        assertThat(reads.observedHikeIds).containsExactly(hikeA.id, hikeB.id)

        // It is an ordinary pinned hike again: edits follow, and deleting it prunes it again.
        repository.renameHike(hikeA.id, "Thumsee Renamed")
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)?.title).isEqualTo("Thumsee Renamed")
        repository.deleteHike(hikeA.id)
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNull()
    }

    @Test
    fun aHikeDeletedWhileItWasTheOneLastOpenedIsDrawnByItsPinnedWidgetOnceRestoredAndByBothOnceOpened() = runTest {
        val hikeA = thumseeLoop()
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA, otherHike())),
            installedWidgetPins = { setOf(hikeA.id) }
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeA.id)
        runCurrent()
        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeA.id)
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNotNull()

        harness.repository.deleteHike(hikeA.id)
        runCurrent()
        assertThat(harness.snapshotStore.loadSelectedTrail()).isNull()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNull()

        // Restoring opens nothing, so the widget that follows the hike last opened stays as it is.
        harness.repository.restoreHikeForTest(hikeA)
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)?.hikeId).isEqualTo(hikeA.id)
        assertThat(harness.snapshotStore.loadSelectedTrail()).isNull()

        harness.coordinator.onHikeSelected(hikeA.id)
        runCurrent()
        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeA.id)
    }

    /**
     * A hike restored under an earlier version came back to a widget that read *Trail unavailable*
     * for good. The first start after the update draws it, open or not.
     */
    @Test
    fun aStartWritesTheSnapshotAPlacedWidgetLacksAlsoForTheHikeLastOpened() = runTest {
        val hikeA = thumseeLoop()
        val hikeB = otherHike()
        val snapshotStore = FakeWidgetSnapshotStore()
        snapshotStore.saveSelectedTrail(SharedTrailSnapshot.fromHike(hikeB, startInstant.toEpochMilli()))
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA, hikeB)),
            snapshotStore = snapshotStore,
            installedWidgetPins = {
                // Glance's answer comes after the open hike was first published.
                delay(1_000L)
                setOf(hikeA.id, hikeB.id)
            }
        )

        harness.coordinator.start()
        runCurrent()
        assertThat(snapshotStore.listPinnedHikeIds()).isEmpty()
        advanceTimeBy(1_001L)
        runCurrent()

        assertThat(snapshotStore.listPinnedHikeIds()).containsExactly(hikeA.id, hikeB.id)
    }

    @Test
    fun aHikeNoWidgetIsPinnedToGetsNoPinnedSnapshotWhenItIsOpened() = runTest {
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(otherHike())),
            installedWidgetPins = { emptySet() }
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(otherHike().id)
        runCurrent()

        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(otherHike().id)
        assertThat(harness.snapshotStore.listPinnedHikeIds()).isEmpty()
    }

    /**
     * The library's list and a hike's own read are two queries. A route read before its hike was
     * deleted, reaching the widgets after the prune, must not bring the deleted hike's snapshot back.
     */
    @Test
    fun aReadThatLagsBehindADeletionBringsNoSnapshotBack() = runTest {
        val hikeA = thumseeLoop()
        val repository = FakeHikeRepository(listOf(hikeA, otherHike()))
        val harness = createHarness(
            repository = repository,
            installedWidgetPins = { setOf(hikeA.id) },
            coordinatorRepository = object : HikeRepository by repository {
                override fun observeHike(hikeId: HikeId): Flow<Hike?> = flow {
                    emit(hikeA)
                    delay(1_000L)
                    emit(hikeA.copy(title = "Read Before The Deletion"))
                    awaitCancellation()
                }
            }
        )
        harness.coordinator.start()
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNotNull()

        repository.deleteHike(hikeA.id)
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNull()
        advanceTimeBy(1_001L)
        runCurrent()

        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNull()
    }

    /** A save cannot be stopped once it began, so it asks again whether its hike is still there. */
    @Test
    fun aSaveUnderWayWhenItsHikeIsDeletedLeavesNoSnapshotBehind() = runTest {
        val hikeA = thumseeLoop()
        val snapshotStore = FakeWidgetSnapshotStore()
        val saveReached = CompletableDeferred<Unit>()
        val slowDisk = CompletableDeferred<Unit>()
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA, otherHike())),
            snapshotStore = snapshotStore,
            installedWidgetPins = { setOf(hikeA.id) },
            coordinatorStore = object : WidgetSnapshotStore by snapshotStore {
                override suspend fun updatePinnedTrail(
                    hikeId: HikeId,
                    transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?
                ): Boolean {
                    saveReached.complete(Unit)
                    slowDisk.await()
                    return snapshotStore.updatePinnedTrail(hikeId, transform)
                }
            }
        )
        harness.coordinator.start()
        runCurrent()
        assertThat(saveReached.isCompleted).isTrue()

        harness.repository.deleteHike(hikeA.id)
        runCurrent()
        slowDisk.complete(Unit)
        runCurrent()

        assertThat(snapshotStore.listPinnedHikeIds()).isEmpty()
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    /** The widget that follows the last opened hike asks the same, also when it had nothing to prune. */
    @Test
    fun aSelectedSaveUnderWayWhenItsHikeIsDeletedLeavesNoSnapshotBehind() = runTest {
        val hikeA = thumseeLoop()
        val snapshotStore = FakeWidgetSnapshotStore()
        val saveReached = CompletableDeferred<Unit>()
        val slowDisk = CompletableDeferred<Unit>()
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA, otherHike())),
            snapshotStore = snapshotStore,
            installedWidgetPins = { emptySet() },
            coordinatorStore = object : WidgetSnapshotStore by snapshotStore {
                override suspend fun updateSelectedTrail(
                    transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?
                ): Boolean {
                    saveReached.complete(Unit)
                    slowDisk.await()
                    return snapshotStore.updateSelectedTrail(transform)
                }
            }
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeA.id)
        runCurrent()
        assertThat(saveReached.isCompleted).isTrue()

        harness.repository.deleteHike(hikeA.id)
        runCurrent()
        slowDisk.complete(Unit)
        runCurrent()

        assertThat(snapshotStore.loadSelectedTrail()).isNull()
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    /**
     * The hike's own observer sees states, not steps: a deletion and a return it had no turn between
     * look to it like no change at all, while the prune in between took the snapshot.
     */
    @Test
    fun aHikeDeletedAndRestoredBeforeItsObserverHadATurnIsDrawnAgain() = runTest {
        val hikeA = thumseeLoop()
        val repository = FakeHikeRepository(listOf(hikeA))
        val deletedAndRestored = CompletableDeferred<Unit>()
        val harness = createHarness(
            repository = repository,
            installedWidgetPins = { setOf(hikeA.id) },
            coordinatorRepository = object : HikeRepository by repository {
                override val hikes: Flow<List<HikeSummary>> = flow {
                    val library = repository.hikes.first()
                    emit(library)
                    deletedAndRestored.await()
                    emit(emptyList())
                    emit(library)
                }
            }
        )
        harness.coordinator.start()
        runCurrent()
        val drawn = harness.snapshotStore.loadPinnedTrail(hikeA.id)
        assertThat(drawn).isNotNull()

        deletedAndRestored.complete(Unit)
        runCurrent()

        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isEqualTo(drawn)
    }

    /** A full disk is no reason to forget a widget: the library's next change finds what is missing. */
    @Test
    fun aSnapshotThatCouldNotBeWrittenIsWrittenAtTheLibrarysNextChange() = runTest {
        val hikeA = thumseeLoop()
        val snapshotStore = FakeWidgetSnapshotStore()
        var diskIsFull = true
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA)),
            snapshotStore = snapshotStore,
            installedWidgetPins = { setOf(hikeA.id) },
            coordinatorStore = object : WidgetSnapshotStore by snapshotStore {
                override suspend fun updatePinnedTrail(
                    hikeId: HikeId,
                    transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?
                ): Boolean = !diskIsFull && snapshotStore.updatePinnedTrail(hikeId, transform)
            }
        )
        harness.coordinator.start()
        runCurrent()
        assertThat(snapshotStore.listPinnedHikeIds()).isEmpty()
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)

        diskIsFull = false
        harness.repository.restoreHikeForTest(otherHike())
        runCurrent()

        assertThat(snapshotStore.listPinnedHikeIds()).containsExactly(hikeA.id)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(1)
    }

    /** Nor is a hike missed whose own read comes back before the library's list has it. */
    @Test
    fun aHikeReadBeforeTheLibrarysListHasItIsDrawnOnceItDoes() = runTest {
        val hikeA = thumseeLoop()
        val repository = FakeHikeRepository(listOf(hikeA))
        val harness = createHarness(
            repository = repository,
            installedWidgetPins = { setOf(hikeA.id) },
            coordinatorRepository = object : HikeRepository by repository {
                override val hikes: Flow<List<HikeSummary>> = repository.hikes.onEach { delay(1_000L) }
            }
        )

        harness.coordinator.start()
        runCurrent()
        assertThat(harness.snapshotStore.listPinnedHikeIds()).isEmpty()
        advanceTimeBy(1_001L)
        runCurrent()

        assertThat(harness.snapshotStore.listPinnedHikeIds()).containsExactly(hikeA.id)
    }

    /** What the stand-in holds is gone at the end of the launch, so no widget is given it to draw. */
    @Test
    fun aLaunchOnTemporaryStorageWritesNoSnapshotForAPlacedWidget() = runTest {
        val hikeA = thumseeLoop()
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA)),
            installedWidgetPins = { setOf(hikeA.id) },
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )

        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeA.id)
        runCurrent()

        assertThat(harness.snapshotStore.listPinnedHikeIds()).isEmpty()
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    private fun TestScope.createHarness(
        repository: FakeHikeRepository,
        installedWidgetPins: InstalledTrailWidgetPins,
        snapshotStore: FakeWidgetSnapshotStore = FakeWidgetSnapshotStore(),
        libraryStorage: LibraryStorage = LibraryStorage.Durable,
        coordinatorRepository: HikeRepository = repository,
        coordinatorStore: WidgetSnapshotStore = snapshotStore
    ): CoordinatorHarness {
        val clock = TestClock(startInstant)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val updateDispatcher = FakeWidgetUpdateDispatcher(snapshotStore)
        val coordinator = TrailWidgetSnapshotCoordinator(
            recordingWidgetSync = RecordingWidgetSync(
                recordingController = FakeRecordingController(),
                snapshotStore = snapshotStore,
                updateDispatcher = updateDispatcher,
                clock = clock,
                minuteTicks = FakeMinuteTicks(),
                defaultDispatcher = dispatcher,
                applicationScope = backgroundScope
            ),
            trailWalkWidgetSync = TrailWalkWidgetSync(
                trailWalkController = FakeTrailWalkController(),
                hikeRepository = repository,
                snapshotStore = snapshotStore,
                updateDispatcher = updateDispatcher,
                clock = clock,
                defaultDispatcher = dispatcher,
                applicationScope = backgroundScope
            ),
            hikeRepository = coordinatorRepository,
            snapshotStore = coordinatorStore,
            updateDispatcher = updateDispatcher,
            clock = clock,
            installedWidgetPins = installedWidgetPins,
            defaultDispatcher = dispatcher,
            applicationScope = backgroundScope,
            libraryStorage = libraryStorage
        )
        return CoordinatorHarness(repository, snapshotStore, updateDispatcher, clock, coordinator)
    }

    private fun thumseeLoop(): Hike = sampleHike(
        id = "hike-a",
        title = "Thumsee Loop",
        route = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
        )
    )

    private fun otherHike(): Hike = sampleHike(
        id = "hike-b",
        title = "Alpine Ridge",
        route = listOf(
            RouteCoordinate(47.700, 12.900, elevationMeters = 800.0),
            RouteCoordinate(47.705, 12.906, elevationMeters = 920.0)
        )
    )

    private fun sampleHike(id: String, title: String, route: List<RouteCoordinate>): Hike = Hike(
        id = HikeId(id),
        title = title,
        distanceMeters = RouteGeometry.routeLengthMeters(route),
        dateEpochMillis = startInstant.toEpochMilli(),
        tintHex = "#34C759FF",
        route = route
    )

    /** The library, noting whose route is asked for. */
    private class ReadNotingRepository(private val library: HikeRepository) : HikeRepository by library {
        val observedHikeIds = mutableSetOf<HikeId>()

        override fun observeHike(hikeId: HikeId): Flow<Hike?> {
            observedHikeIds += hikeId
            return library.observeHike(hikeId)
        }
    }

    private data class CoordinatorHarness(
        val repository: FakeHikeRepository,
        val snapshotStore: FakeWidgetSnapshotStore,
        val updateDispatcher: FakeWidgetUpdateDispatcher,
        val clock: TestClock,
        val coordinator: TrailWidgetSnapshotCoordinator
    )
}
