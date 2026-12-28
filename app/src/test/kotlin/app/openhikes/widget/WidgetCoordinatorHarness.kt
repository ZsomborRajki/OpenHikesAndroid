package app.openhikes.widget

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.location.RecordingWidgetSync
import app.openhikes.core.location.TrailWalkWidgetSync
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeMinuteTicks
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import app.openhikes.core.testing.android.FakeWidgetUpdateDispatcher
import java.time.Instant
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

internal fun TestScope.createWidgetHarness(
    repository: FakeHikeRepository,
    installedWidgetPins: InstalledTrailWidgetPins,
    snapshotStore: FakeWidgetSnapshotStore = FakeWidgetSnapshotStore(),
    libraryStorage: LibraryStorage = LibraryStorage.Durable,
    coordinatorRepository: HikeRepository = repository,
    coordinatorStore: WidgetSnapshotStore = snapshotStore,
    clock: TestClock = TestClock(Instant.ofEpochMilli(1_750_000_000_000L))
): WidgetCoordinatorHarness {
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
    return WidgetCoordinatorHarness(repository, snapshotStore, updateDispatcher, clock, coordinator)
}

internal data class WidgetCoordinatorHarness(
    val repository: FakeHikeRepository,
    val snapshotStore: FakeWidgetSnapshotStore,
    val updateDispatcher: FakeWidgetUpdateDispatcher,
    val clock: TestClock,
    val coordinator: TrailWidgetSnapshotCoordinator
)
