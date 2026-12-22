package app.openhikes.widget

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.location.RecordingWidgetSync
import app.openhikes.core.location.TrailWalkWidgetSync
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.arrivalEpochMillis
import app.openhikes.core.model.isWalkLiveAt
import app.openhikes.core.model.widgetPosition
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailWidgetSnapshotCoordinatorTest {
    private val startInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    @Test
    fun theSelectedSnapshotAnOlderReleaseWroteGainsItsProfileAtStartWithNoHikeOpened() = runTest {
        val hike = otherHike()
        val harness = createHarness(listOf(hike), StandardTestDispatcher(testScheduler), backgroundScope)
        // As an older release wrote it: the same route, without the elevation profile.
        val written = SharedTrailSnapshot.fromHike(hike, updatedAtEpochMillis = harness.clock.nowEpochMillis())
        assertThat(written.elevationProfileMeters).isNotNull()
        harness.snapshotStore.saveSelectedTrail(
            written.copy(
                elevationProfileMeters = null,
                elevationProfilePauseIndices = null,
                polylineDistancesMeters = null,
                routeRevision = null
            )
        )

        harness.coordinator.start()
        runCurrent()

        val rewritten = checkNotNull(harness.snapshotStore.loadSelectedTrail())
        assertThat(rewritten.hikeId).isEqualTo(hike.id)
        assertThat(rewritten.elevationProfileMeters).isEqualTo(written.elevationProfileMeters)
        assertThat(rewritten.polylineDistancesMeters).isEqualTo(written.polylineDistancesMeters)
        assertThat(rewritten.routeRevision).isEqualTo(written.routeRevision)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isAtLeast(1)
    }

    @Test
    fun aLaunchWithATemporaryLibraryNeitherFollowsNorRewritesTheStoredSelection() = runTest {
        val hike = otherHike()
        val snapshotStore = FakeWidgetSnapshotStore()
        val clock = TestClock(startInstant)
        val written = SharedTrailSnapshot.fromHike(hike, updatedAtEpochMillis = clock.nowEpochMillis())
            .copy(elevationProfileMeters = null, elevationProfilePauseIndices = null)
        snapshotStore.saveSelectedTrail(written)
        val harness = createHarness(
            // The library reads as empty on this launch: its hikes are not gone.
            repository = FakeHikeRepository(emptyList()),
            snapshotStore = snapshotStore,
            clock = clock,
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )

        harness.coordinator.start()
        runCurrent()

        assertThat(snapshotStore.loadSelectedTrail()).isEqualTo(written)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    @Test
    fun aRewriteAtStartKeepsWhenTheWalkItCarriesWasWrittenSoAQuietWalkDoesNotReadAsLiveAgain() = runTest {
        val hike = otherHike()
        val harness = createHarness(listOf(hike), StandardTestDispatcher(testScheduler), backgroundScope)
        val writtenAt = harness.clock.nowEpochMillis()
        val walk = SharedTrailSnapshot.Walk(
            state = SharedTrailSnapshot.Walk.State.ACTIVE,
            coveredFraction = 0.4,
            furthestDistanceMeters = 200.0,
            activeSeconds = 600.0,
            startedAtEpochMillis = writtenAt,
            secondsLeft = 1_800.0,
            metersLeft = 300.0
        )
        // An older release's snapshot of a walk whose process died: nothing has written it since.
        harness.snapshotStore.saveSelectedTrail(
            SharedTrailSnapshot.fromHike(hike, updatedAtEpochMillis = writtenAt)
                .copy(elevationProfileMeters = null, elevationProfilePauseIndices = null, walk = walk)
        )
        harness.clock.advanceBy(Duration.ofMinutes(40))

        harness.coordinator.start()
        runCurrent()

        val rewritten = checkNotNull(harness.snapshotStore.loadSelectedTrail())
        assertThat(rewritten.elevationProfileMeters).isNotNull()
        assertThat(rewritten.walk).isEqualTo(walk)
        assertThat(rewritten.updatedAtEpochMillis).isEqualTo(writtenAt)
        assertThat(rewritten.isWalkLiveAt(harness.clock.nowEpochMillis())).isFalse()
        assertThat(rewritten.arrivalEpochMillis).isEqualTo(writtenAt + 1_800_000L)
    }

    @Test
    fun aChangeOfTextSizeDrawsTheTrailWidgetsAgainAndTheSameSizeDoesNot() = runTest {
        val harness = createHarness(listOf(otherHike()), StandardTestDispatcher(testScheduler), backgroundScope)

        // The size at start is the one the widgets were last drawn at as far as anyone knows.
        harness.coordinator.onFontScale(1f)
        harness.coordinator.onFontScale(1f)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)

        harness.coordinator.onFontScale(2f)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(1)
    }

    @Test
    fun pinnedWidgetRefreshesWhenItsRouteChangesWhileAnotherHikeIsSelectedAndLibraryIdsAreUnchanged() = runTest {
        val originalRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0),
            RouteCoordinate(47.638, 12.868, elevationMeters = 700.0)
        )
        val hikeA = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = originalRouteA)
        val hikeB = otherHike()
        val harness = createHarness(listOf(hikeA, hikeB), StandardTestDispatcher(testScheduler), backgroundScope)
        val initialPinned = SharedTrailSnapshot.fromHike(hikeA, updatedAtEpochMillis = harness.clock.nowEpochMillis())
        harness.snapshotStore.savePinnedTrail(initialPinned)
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()

        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeB.id)
        val updatesBeforeEdit = harness.updateDispatcher.trailWidgetUpdateCount

        // Edit hike A's route while keeping its title, tint, and library membership {A, B} identical.
        harness.clock.advanceBy(Duration.ofMinutes(5))
        val editedRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.636, 12.870, elevationMeters = 680.0),
            RouteCoordinate(47.644, 12.880, elevationMeters = 920.0, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.650, 12.888, elevationMeters = 1_050.0)
        )
        assertThat(harness.repository.applyRouteEdit(hikeA.id, originalRouteA, editedLineFor(editedRouteA)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        val expectedEdited = SharedTrailSnapshot.fromHike(
            hike = hikeA.copy(route = editedRouteA, distanceMeters = RouteGeometry.routeLengthMeters(editedRouteA)),
            updatedAtEpochMillis = harness.clock.nowEpochMillis()
        )
        val refreshedPinned = checkNotNull(harness.snapshotStore.loadPinnedTrail(hikeA.id))
        assertThat(refreshedPinned).isEqualTo(expectedEdited)
        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeB.id)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesBeforeEdit + 1)

        // Reverting hike A's route edit while hike B stays selected also refreshes the pinned snapshot.
        harness.clock.advanceBy(Duration.ofMinutes(2))
        assertThat(harness.repository.revertRouteEdit(hikeA.id, editedRouteA))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        val revertedPinned = checkNotNull(harness.snapshotStore.loadPinnedTrail(hikeA.id))
        assertThat(revertedPinned.hasSameTrailContent(initialPinned)).isTrue()
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesBeforeEdit + 2)
    }

    /**
     * A launch whose library could not be opened reads an empty library, which is no evidence that
     * a pinned or selected hike was deleted: every snapshot stays, and opening a hike saved only in
     * the stand-in replaces none of them.
     */
    @Test
    fun aLaunchOnTemporaryStorageKeepsEverySnapshotItsEmptyLibraryLacks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestClock(startInstant)
        val snapshotStore = FakeWidgetSnapshotStore()
        val pinned = otherHike()
        val selected = sampleHike(
            id = "hike-a",
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            route = listOf(RouteCoordinate(47.630, 12.860), RouteCoordinate(47.634, 12.864))
        )
        snapshotStore.savePinnedTrail(
            SharedTrailSnapshot.fromHike(pinned, updatedAtEpochMillis = clock.nowEpochMillis())
        )
        snapshotStore.saveSelectedTrail(
            SharedTrailSnapshot.fromHike(selected, updatedAtEpochMillis = clock.nowEpochMillis())
        )
        val thisLaunchOnly = sampleHike(
            id = "saved-this-launch",
            title = "Gone At The End Of The Launch",
            tintHex = "#0A84FFFF",
            route = listOf(RouteCoordinate(47.700, 12.900), RouteCoordinate(47.705, 12.906))
        )
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(thisLaunchOnly)),
            snapshotStore = snapshotStore,
            clock = clock,
            dispatcher = dispatcher,
            scope = backgroundScope,
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )

        harness.coordinator.start()
        harness.coordinator.onHikeSelected(thisLaunchOnly.id)
        runCurrent()

        assertThat(snapshotStore.listPinnedHikeIds()).containsExactly(pinned.id)
        assertThat(snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(selected.id)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    @Test
    fun freshCoordinatorStartRefreshesStalePinnedSnapshotWhosePersistedRouteChanged() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val staleRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 600.0)
        )
        val persistedRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.638, 12.872, elevationMeters = 740.0),
            RouteCoordinate(47.646, 12.884, elevationMeters = 960.0)
        )
        val hikeAStale = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = staleRouteA)
        val hikeAPersisted = hikeAStale.copy(
            route = persistedRouteA,
            distanceMeters = RouteGeometry.routeLengthMeters(persistedRouteA)
        )
        val clock = TestClock(startInstant)
        val snapshotStore = FakeWidgetSnapshotStore()
        snapshotStore.savePinnedTrail(
            SharedTrailSnapshot.fromHike(hikeAStale, updatedAtEpochMillis = clock.nowEpochMillis())
        )
        clock.advanceBy(Duration.ofHours(1))

        val repository = FakeHikeRepository(listOf(hikeAPersisted, otherHike()))
        val firstHarness = createHarness(
            repository = repository,
            snapshotStore = snapshotStore,
            clock = clock,
            dispatcher = dispatcher,
            scope = backgroundScope
        )
        firstHarness.coordinator.start()
        runCurrent()

        val expectedPersisted = SharedTrailSnapshot.fromHike(
            hike = hikeAPersisted,
            updatedAtEpochMillis = clock.nowEpochMillis()
        )
        val refreshed = checkNotNull(snapshotStore.loadPinnedTrail(hikeAPersisted.id))
        assertThat(refreshed).isEqualTo(expectedPersisted)
        assertThat(firstHarness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(1)

        // A second fresh coordinator start when the persisted pinned snapshot already matches is a no-op.
        clock.advanceBy(Duration.ofMinutes(10))
        val secondHarness = createHarness(
            repository = repository,
            snapshotStore = snapshotStore,
            clock = clock,
            dispatcher = dispatcher,
            scope = backgroundScope
        )
        secondHarness.coordinator.start()
        runCurrent()

        assertThat(snapshotStore.loadPinnedTrail(hikeAPersisted.id)?.updatedAtEpochMillis)
            .isEqualTo(refreshed.updatedAtEpochMillis)
        assertThat(secondHarness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    @Test
    fun pinnedWidgetRefreshesOnElevationFillRenameAndTintChangeWhileAnotherHikeIsSelected() = runTest {
        val flatRouteA = listOf(
            RouteCoordinate(47.630, 12.860),
            RouteCoordinate(47.635, 12.865),
            RouteCoordinate(47.640, 12.870)
        )
        val hikeA = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = flatRouteA)
        val hikeB = otherHike()
        val harness = createHarness(listOf(hikeA, hikeB), StandardTestDispatcher(testScheduler), backgroundScope)
        harness.snapshotStore.savePinnedTrail(
            SharedTrailSnapshot.fromHike(hikeA, updatedAtEpochMillis = harness.clock.nowEpochMillis())
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()
        val baselineUpdates = harness.updateDispatcher.trailWidgetUpdateCount

        // 1. Elevation fill changes only elevations (title, tint, distance, lat/lon, and library IDs stay identical).
        val samples = RouteHeightSamples(
            routePointCount = flatRouteA.size,
            indexes = listOf(0, 2),
            coordinates = listOf(flatRouteA[0], flatRouteA[2]),
            heights = listOf(520.0, 820.0),
            routeRevision = TrailWalkRecord.routeRevision(flatRouteA)
        )
        assertThat(harness.repository.fillHikeElevation(hikeA.id, samples).getOrThrow()).isTrue()
        runCurrent()
        val afterElevation = checkNotNull(harness.snapshotStore.loadPinnedTrail(hikeA.id))
        assertThat(afterElevation.elevationLowMeters).isWithin(1e-6).of(520.0)
        assertThat(afterElevation.elevationHighMeters).isWithin(1e-6).of(820.0)
        assertThat(afterElevation.elevationGainMeters).isGreaterThan(200.0)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(baselineUpdates + 1)

        // 2. Rename and tint updates while hike B stays selected.
        assertThat(harness.repository.renameHike(hikeA.id, "Morning Thumsee").isSuccess).isTrue()
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)?.title).isEqualTo("Morning Thumsee")
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(baselineUpdates + 2)

        val style = RouteStyleUpdate("#D85A17FF", RouteBorder.NONE_HEX, 3.0, RouteLinePattern.SOLID)
        assertThat(harness.repository.updateRouteStyle(hikeA.id, style).isSuccess).isTrue()
        runCurrent()
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)?.tintHex).isEqualTo("#D85A17FF")
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(baselineUpdates + 3)

        // 3. Non-widget metadata (adding a trail place) does not trigger a redundant pinned widget redraw.
        val place = TrailPoint("place-1", hikeA.id, GeoCoordinate(47.635, 12.865), name = "Lookout")
        assertThat(harness.repository.addPlace(hikeA.id, place).getOrThrow()).isTrue()
        runCurrent()
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(baselineUpdates + 3)
        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeB.id)
    }

    @Test
    fun hikePinnedAfterCoordinatorStartTracksEditsAndPrunesOnDelete() = runTest {
        val routeA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
        )
        val hikeA = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = routeA)
        val hikeB = otherHike()
        val harness = createHarness(listOf(hikeA, hikeB), StandardTestDispatcher(testScheduler), backgroundScope)
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()

        // Pin hike A after startup (just like TrailWidgetConfigActivity does).
        harness.snapshotStore.savePinnedTrail(
            SharedTrailSnapshot.fromHike(hikeA, updatedAtEpochMillis = harness.clock.nowEpochMillis())
        )
        harness.coordinator.onInstalledWidgetsChanged()
        runCurrent()
        val updatesBeforeEdit = harness.updateDispatcher.trailWidgetUpdateCount

        val longerRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.638, 12.872, elevationMeters = 780.0),
            RouteCoordinate(47.648, 12.888, elevationMeters = 990.0)
        )
        assertThat(harness.repository.applyRouteEdit(hikeA.id, routeA, editedLineFor(longerRouteA)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        val updatedPinned = checkNotNull(harness.snapshotStore.loadPinnedTrail(hikeA.id))
        assertThat(updatedPinned.totalDistanceMeters)
            .isWithin(1e-6)
            .of(RouteGeometry.routeLengthMeters(longerRouteA))
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesBeforeEdit + 1)

        // Deleting hike A prunes its pinned snapshot without affecting selected hike B.
        assertThat(harness.repository.deleteHike(hikeA.id).isSuccess).isTrue()
        runCurrent()

        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)).isNull()
        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeB.id)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesBeforeEdit + 2)
    }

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
            snapshotStore = FakeWidgetSnapshotStore(),
            clock = TestClock(startInstant),
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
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
            snapshotStore = FakeWidgetSnapshotStore(),
            clock = TestClock(startInstant),
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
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
        val clock = TestClock(startInstant)
        snapshotStore.saveSelectedTrail(SharedTrailSnapshot.fromHike(hikeB, clock.nowEpochMillis()))
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA, hikeB)),
            snapshotStore = snapshotStore,
            clock = clock,
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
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
        val harness = createHarness(listOf(otherHike()), StandardTestDispatcher(testScheduler), backgroundScope)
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
            snapshotStore = FakeWidgetSnapshotStore(),
            clock = TestClock(startInstant),
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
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
            clock = TestClock(startInstant),
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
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

    /** Nor is a hike missed whose own read comes back before the library's list has it. */
    @Test
    fun aHikeReadBeforeTheLibrarysListHasItIsDrawnOnceItDoes() = runTest {
        val hikeA = thumseeLoop()
        val repository = FakeHikeRepository(listOf(hikeA))
        val harness = createHarness(
            repository = repository,
            snapshotStore = FakeWidgetSnapshotStore(),
            clock = TestClock(startInstant),
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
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
            snapshotStore = FakeWidgetSnapshotStore(),
            clock = TestClock(startInstant),
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
            installedWidgetPins = { setOf(hikeA.id) },
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )

        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeA.id)
        runCurrent()

        assertThat(harness.snapshotStore.listPinnedHikeIds()).isEmpty()
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
    }

    @Test
    fun pinnedRouteRefreshDuringActiveRecordingPersistsSnapshotWhileSuppressingWidgetRedraw() = runTest {
        val routeA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
        )
        val hikeA = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = routeA)
        val hikeB = otherHike()
        val harness = createHarness(listOf(hikeA, hikeB), StandardTestDispatcher(testScheduler), backgroundScope)
        val now = harness.clock.nowEpochMillis()
        harness.snapshotStore.savePinnedTrail(SharedTrailSnapshot.fromHike(hikeA, updatedAtEpochMillis = now))
        harness.snapshotStore.saveRecording(
            SharedRecordingSnapshot(
                sessionId = "rec-live",
                startedAtEpochMillis = now,
                distanceMeters = 500.0,
                pointCount = 10,
                polyline = listOf(GeoCoordinate(47.630, 12.860)),
                updatedAtEpochMillis = now
            )
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()
        harness.updateDispatcher.reset()

        val editedRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.640, 12.875, elevationMeters = 840.0)
        )
        assertThat(harness.repository.applyRouteEdit(hikeA.id, routeA, editedLineFor(editedRouteA)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        val refreshed = checkNotNull(harness.snapshotStore.loadPinnedTrail(hikeA.id))
        assertThat(refreshed.totalDistanceMeters).isWithin(1e-6).of(RouteGeometry.routeLengthMeters(editedRouteA))
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(0)
        assertThat(harness.updateDispatcher.suppressedTrailUpdateCount).isEqualTo(1)
    }

    @Test
    fun pinnedHikeContinuesRefreshingAcrossSelectionHandoffsBetweenPinnedAndOtherHike() = runTest {
        val routeV1 = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
        )
        val hikeA = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = routeV1)
        val hikeB = otherHike()
        val harness = createHarness(listOf(hikeA, hikeB), StandardTestDispatcher(testScheduler), backgroundScope)
        harness.snapshotStore.savePinnedTrail(
            SharedTrailSnapshot.fromHike(hikeA, updatedAtEpochMillis = harness.clock.nowEpochMillis())
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeA.id)
        runCurrent()

        // Switch selection from pinned hike A to hike B, then edit A's route.
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()
        val updatesBeforeAwayEdit = harness.updateDispatcher.trailWidgetUpdateCount

        val routeV2 = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.638, 12.872, elevationMeters = 750.0)
        )
        assertThat(harness.repository.applyRouteEdit(hikeA.id, routeV1, editedLineFor(routeV2)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)?.totalDistanceMeters)
            .isWithin(1e-6)
            .of(RouteGeometry.routeLengthMeters(routeV2))
        assertThat(harness.snapshotStore.loadSelectedTrail()?.hikeId).isEqualTo(hikeB.id)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesBeforeAwayEdit + 1)

        // Switch selection back to hike A and edit A again: both selected and pinned refresh with one redraw.
        harness.coordinator.onHikeSelected(hikeA.id)
        runCurrent()
        val updatesBeforeSelectedEdit = harness.updateDispatcher.trailWidgetUpdateCount

        val routeV3 = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.644, 12.882, elevationMeters = 910.0)
        )
        assertThat(harness.repository.applyRouteEdit(hikeA.id, routeV2, editedLineFor(routeV3)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        val expectedLengthV3 = RouteGeometry.routeLengthMeters(routeV3)
        assertThat(harness.snapshotStore.loadSelectedTrail()?.totalDistanceMeters).isWithin(1e-6).of(expectedLengthV3)
        assertThat(harness.snapshotStore.loadPinnedTrail(hikeA.id)?.totalDistanceMeters)
            .isWithin(1e-6)
            .of(expectedLengthV3)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesBeforeSelectedEdit + 1)
    }

    @Test
    fun pinLeftBehindByARemovedWidgetStopsBeingRefreshed() = runTest {
        val routeA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
        )
        val hikeA = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = routeA)
        val hikeB = otherHike()
        val snapshotStore = FakeWidgetSnapshotStore()
        var installedPins = setOf(hikeA.id)
        val harness = createHarness(
            repository = FakeHikeRepository(listOf(hikeA, hikeB)),
            snapshotStore = snapshotStore,
            clock = TestClock(startInstant),
            dispatcher = StandardTestDispatcher(testScheduler),
            scope = backgroundScope,
            installedWidgetPins = { installedPins }
        )
        val pinnedBefore = SharedTrailSnapshot.fromHike(hikeA, updatedAtEpochMillis = harness.clock.nowEpochMillis())
        snapshotStore.savePinnedTrail(pinnedBefore)
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()

        // The only widget pinning hike A is removed; its snapshot file stays behind.
        installedPins = emptySet()
        harness.coordinator.onInstalledWidgetsChanged()
        runCurrent()
        val updatesBeforeEdit = harness.updateDispatcher.trailWidgetUpdateCount

        val editedRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.640, 12.875, elevationMeters = 840.0)
        )
        assertThat(harness.repository.applyRouteEdit(hikeA.id, routeA, editedLineFor(editedRouteA)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        assertThat(snapshotStore.loadPinnedTrail(hikeA.id)).isEqualTo(pinnedBefore)
        assertThat(harness.updateDispatcher.trailWidgetUpdateCount).isEqualTo(updatesBeforeEdit)
    }

    @Test
    fun routeRefreshKeepsTheStoredWalkStateInsteadOfTheOneItReadBeforeRebuilding() = runTest {
        val routeA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
        )
        val hikeA = sampleHike(id = "hike-a", title = "Thumsee Loop", tintHex = "#34C759FF", route = routeA)
        val hikeB = otherHike()
        val harness = createHarness(listOf(hikeA, hikeB), StandardTestDispatcher(testScheduler), backgroundScope)
        val walk = SharedTrailSnapshot.Walk(
            state = SharedTrailSnapshot.Walk.State.ACTIVE,
            coveredFraction = 0.4,
            furthestDistanceMeters = 200.0,
            activeSeconds = 600.0,
            startedAtEpochMillis = harness.clock.nowEpochMillis(),
            metersLeft = 300.0
        )
        harness.snapshotStore.savePinnedTrail(
            SharedTrailSnapshot.fromHike(hikeA, updatedAtEpochMillis = harness.clock.nowEpochMillis()).copy(walk = walk)
        )
        harness.coordinator.start()
        harness.coordinator.onHikeSelected(hikeB.id)
        runCurrent()

        // The walk ends and its progress is cleared from the pinned snapshot, then the route changes.
        harness.snapshotStore.updatePinnedTrail(hikeA.id) { it?.copy(walk = null, liveFix = null) }
        val editedRouteA = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.640, 12.875, elevationMeters = 840.0)
        )
        assertThat(harness.repository.applyRouteEdit(hikeA.id, routeA, editedLineFor(editedRouteA)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        val refreshed = checkNotNull(harness.snapshotStore.loadPinnedTrail(hikeA.id))
        assertThat(refreshed.totalDistanceMeters).isWithin(1e-6).of(RouteGeometry.routeLengthMeters(editedRouteA))
        assertThat(refreshed.walk).isNull()
        assertThat(refreshed.liveFix).isNull()
    }

    @Test
    fun editingAnOmittedBendClearsDirectionEvenWhenTheDecimatedLineIsIdentical() = runTest {
        val original = (0..400).map { index ->
            RouteCoordinate(if (index == 1) 0.01 else 0.0, index * 0.0001)
        }
        val hike = sampleHike("trail", "Trail", "#34C759FF", original)
        val harness = createHarness(listOf(hike), StandardTestDispatcher(testScheduler), backgroundScope)
        val now = harness.clock.nowEpochMillis()
        val matched = RouteProfile.from(original).distances[1]
        val snapshot = SharedTrailSnapshot.fromHike(
            hike = hike,
            updatedAtEpochMillis = now,
            liveFix = SharedTrailSnapshot.LiveFix(original[1].coordinate, matched, 0.0, now),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.4,
                furthestDistanceMeters = matched,
                activeSeconds = 600.0,
                startedAtEpochMillis = now,
                direction = TrailWalkDirection.TOWARDS_START
            )
        )
        assertThat(snapshot.widgetPosition).isNotNull()
        harness.snapshotStore.savePinnedTrail(snapshot)
        harness.coordinator.start()
        runCurrent()

        val edited = original.toMutableList().apply { this[1] = this[1].copy(latitude = -0.01) }
        assertThat(harness.repository.applyRouteEdit(hike.id, original, editedLineFor(edited)))
            .isInstanceOf(RouteEditOutcome.Saved::class.java)
        runCurrent()

        val refreshed = checkNotNull(harness.snapshotStore.loadPinnedTrail(hike.id))
        assertThat(refreshed.polyline).isEqualTo(snapshot.polyline)
        assertThat(refreshed.polylineDistancesMeters).isEqualTo(snapshot.polylineDistancesMeters)
        assertThat(refreshed.widgetPosition).isNull()
        assertThat(refreshed.progressFraction).isEqualTo(snapshot.progressFraction)
    }

    private fun createHarness(
        hikes: List<Hike>,
        dispatcher: TestDispatcher,
        scope: CoroutineScope
    ): CoordinatorHarness = createHarness(
        repository = FakeHikeRepository(hikes),
        snapshotStore = FakeWidgetSnapshotStore(),
        clock = TestClock(startInstant),
        dispatcher = dispatcher,
        scope = scope
    )

    private fun createHarness(
        repository: FakeHikeRepository,
        snapshotStore: FakeWidgetSnapshotStore,
        clock: TestClock,
        dispatcher: TestDispatcher,
        scope: CoroutineScope,
        installedWidgetPins: InstalledTrailWidgetPins = InstalledTrailWidgetPins { snapshotStore.listPinnedHikeIds() },
        libraryStorage: LibraryStorage = LibraryStorage.Durable,
        coordinatorRepository: HikeRepository = repository,
        coordinatorStore: WidgetSnapshotStore = snapshotStore
    ): CoordinatorHarness {
        val updateDispatcher = FakeWidgetUpdateDispatcher(snapshotStore)
        val recordingSync = RecordingWidgetSync(
            recordingController = FakeRecordingController(),
            snapshotStore = snapshotStore,
            updateDispatcher = updateDispatcher,
            clock = clock,
            minuteTicks = FakeMinuteTicks(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        val walkSync = TrailWalkWidgetSync(
            trailWalkController = FakeTrailWalkController(),
            hikeRepository = repository,
            snapshotStore = snapshotStore,
            updateDispatcher = updateDispatcher,
            clock = clock,
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        val coordinator = TrailWidgetSnapshotCoordinator(
            recordingWidgetSync = recordingSync,
            trailWalkWidgetSync = walkSync,
            hikeRepository = coordinatorRepository,
            snapshotStore = coordinatorStore,
            updateDispatcher = updateDispatcher,
            clock = clock,
            installedWidgetPins = installedWidgetPins,
            defaultDispatcher = dispatcher,
            applicationScope = scope,
            libraryStorage = libraryStorage
        )
        return CoordinatorHarness(
            repository = repository,
            snapshotStore = snapshotStore,
            updateDispatcher = updateDispatcher,
            clock = clock,
            coordinator = coordinator
        )
    }

    private fun thumseeLoop(): Hike = sampleHike(
        id = "hike-a",
        title = "Thumsee Loop",
        tintHex = "#34C759FF",
        route = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 520.0),
            RouteCoordinate(47.634, 12.864, elevationMeters = 610.0)
        )
    )

    private fun otherHike(): Hike = sampleHike(
        id = "hike-b",
        title = "Alpine Ridge",
        tintHex = "#0A84FFFF",
        route = listOf(
            RouteCoordinate(47.700, 12.900, elevationMeters = 800.0),
            RouteCoordinate(47.705, 12.906, elevationMeters = 920.0)
        )
    )

    private fun sampleHike(id: String, title: String, tintHex: String, route: List<RouteCoordinate>): Hike = Hike(
        id = HikeId(id),
        title = title,
        distanceMeters = RouteGeometry.routeLengthMeters(route),
        dateEpochMillis = startInstant.toEpochMilli(),
        tintHex = tintHex,
        route = route
    )

    private fun editedLineFor(route: List<RouteCoordinate>): EditedLine = EditedLine(
        route = route,
        lengthMeters = RouteGeometry.routeLengthMeters(route),
        removedMeters = 0.0,
        removedSeconds = 0.0,
        revision = TrailWalkRecord.routeRevision(route),
        start = EditedLine.ClockEnd.Unchanged,
        end = EditedLine.ClockEnd.Unchanged,
        cuts = EditedLine.Cuts(range = null),
        steps = emptyList(),
        notOnFoot = RouteEdit.NotOnFoot(isChecked = true)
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
