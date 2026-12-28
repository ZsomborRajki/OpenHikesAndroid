package app.openhikes.widget

import android.appwidget.AppWidgetManager
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWidgetPins
import app.openhikes.core.testing.android.FakeWidgetSnapshotStore
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailWidgetConfiguratorTest {
    private val previousHike = hike("previous", "Previous Ridge")
    private val chosenHike = hike("chosen", "Chosen Lake Loop")
    private val clock = TestClock()
    private val snapshotStore = FakeWidgetSnapshotStore()
    private val pins = FakeTrailWidgetPins()

    @Test
    fun pinningAHikeSavesItsSnapshotThenThePinThenRedraws() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isTrue()

        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)?.title).isEqualTo("Chosen Lake Loop")
        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(chosenHike.id)
        assertThat(pins.redrawnWidgetIds()).containsExactly(WIDGET_ID)
    }

    @Test
    fun aSecondPinKeepsThePausedWalkAndItsOriginalTimes() = runTest {
        val configurator = configurator()
        val paused = configurator.pinAndPause()

        assertThat(configurator.apply(SECOND_WIDGET_ID, chosenHike.id)).isTrue()

        assertThat(pins.pinnedHikeId(SECOND_WIDGET_ID)).isEqualTo(chosenHike.id)
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isEqualTo(paused)
    }

    @Test
    fun reconfiguringTheSameWidgetRefreshesTheTitleWithoutLosingProgress() = runTest {
        val configurator = configurator()
        val paused = configurator.pinAndPause()
        snapshotStore.savePinnedTrail(paused.copy(title = "Earlier name"))

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isTrue()

        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isEqualTo(paused)
    }

    @Test
    fun failedSecondPinKeepsTheFirstWidgetsPausedWalk() = runTest {
        val configurator = configurator()
        val paused = configurator.pinAndPause()
        pins.savePinnedHikeId(SECOND_WIDGET_ID, previousHike.id)
        pins.failSaves = true

        assertThat(configurator.apply(SECOND_WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(SECOND_WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).containsExactly(WIDGET_ID)
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isEqualTo(paused)
    }

    @Test
    fun failedSnapshotWriteKeepsThePreviousPinAndSkipsTheRedraw() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        snapshotStore.failPinnedTrailWrites = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).isEmpty()
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNull()
    }

    @Test
    fun failedPinWriteKeepsThePreviousPinAndSkipsTheRedraw() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failSaves = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).isEmpty()
    }

    @Test
    fun failedPinWriteWhenSwitchingToFollowSelectedKeepsThePin() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failSaves = true

        assertThat(configurator.apply(WIDGET_ID, hikeId = null)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
    }

    @Test
    fun unreadablePinStopsBeforeAnythingChanges() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failLoads = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).isEmpty()
    }

    @Test
    fun failedRedrawPutsThePreviousPinBack() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failRedraws = true

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
    }

    @Test
    fun failedRedrawWhoseRollbackAlsoFailsReportsTheStoredChoice() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        pins.failRedraws = true
        pins.failSavesAfterFailedRedraw = true

        // The new pin stays stored and is what the widget draws next, so setup must not say it kept the old one.
        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isTrue()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(chosenHike.id)
    }

    @Test
    fun retryAfterAFailedSnapshotWriteAppliesTheChoice() = runTest {
        val configurator = configurator()
        snapshotStore.failPinnedTrailWrites = true
        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()

        snapshotStore.failPinnedTrailWrites = false

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isTrue()
        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(chosenHike.id)
    }

    @Test
    fun followingTheSelectedTrailClearsThePinWithoutWritingASnapshot() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)
        val versionBefore = snapshotStore.snapshotVersion.value

        assertThat(configurator.apply(WIDGET_ID, hikeId = null)).isTrue()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isNull()
        assertThat(pins.redrawnWidgetIds()).containsExactly(WIDGET_ID)
        assertThat(snapshotStore.snapshotVersion.value).isEqualTo(versionBefore)
    }

    @Test
    fun aHikeDeletedBeforeItIsPinnedIsNeverPinned() = runTest {
        val configurator = configurator()
        pins.savePinnedHikeId(WIDGET_ID, previousHike.id)

        assertThat(configurator.apply(WIDGET_ID, HikeId("deleted"))).isFalse()

        assertThat(pins.pinnedHikeId(WIDGET_ID)).isEqualTo(previousHike.id)
    }

    @Test
    fun deletionDuringConfigurationWinsButARestoredHikeRefreshesTheOriginalWidget() = runTest {
        val harness = configureSecondWidget(expectSuccess = false) { repository ->
            repository.deleteHike(chosenHike.id)
            runCurrent()
            assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNull()
        }
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNull()
        assertThat(pins.pinnedHikeId(SECOND_WIDGET_ID)).isEqualTo(previousHike.id)
        assertThat(pins.redrawnWidgetIds()).isEmpty()

        val restored = chosenHike.copy(title = "Restored Loop")
        harness.repository.restoreHikeForTest(restored)
        runCurrent()
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)?.title).isEqualTo(restored.title)
    }

    @Test
    fun aSecondPinKeepsTheRestoredRouteAlreadyDrawnByTheFirstWidget() = runTest {
        val restored = chosenHike.copy(title = "Restored Loop", route = chosenHike.route.reversed())
        var drawn: SharedTrailSnapshot? = null
        configureSecondWidget(expectSuccess = true) { repository ->
            repository.deleteHike(chosenHike.id)
            runCurrent()
            assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNull()
            repository.restoreHikeForTest(restored)
            runCurrent()
            drawn = snapshotStore.loadPinnedTrail(chosenHike.id)
            assertThat(drawn?.title).isEqualTo(restored.title)
            assertThat(drawn?.routeRevision).isNotEqualTo(SharedTrailSnapshot.fromHike(chosenHike, 0L).routeRevision)
        }
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isEqualTo(drawn)
    }

    @Test
    fun aSecondPinKeepsARenamePublishedWhileItWasWaiting() = runTest {
        configureSecondWidget(expectSuccess = true) { repository ->
            repository.renameHike(chosenHike.id, "Renamed Loop")
            runCurrent()
            assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)?.title).isEqualTo("Renamed Loop")
        }
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)?.title).isEqualTo("Renamed Loop")
    }

    private suspend fun TestScope.configureSecondWidget(
        expectSuccess: Boolean,
        whileWaiting: suspend (FakeHikeRepository) -> Unit
    ): WidgetCoordinatorHarness {
        val reachedWrite = CompletableDeferred<Unit>()
        val resumeWrite = CompletableDeferred<Unit>()
        var gateWrites = false
        val gatedStore = object : WidgetSnapshotStore by snapshotStore {
            override suspend fun updatePinnedTrail(
                hikeId: HikeId,
                transform: (SharedTrailSnapshot?) -> SharedTrailSnapshot?
            ): Boolean {
                if (gateWrites && hikeId == chosenHike.id) {
                    gateWrites = false
                    reachedWrite.complete(Unit)
                    resumeWrite.await()
                }
                return snapshotStore.updatePinnedTrail(hikeId, transform)
            }
        }
        pins.savePinnedHikeId(WIDGET_ID, chosenHike.id)
        pins.savePinnedHikeId(SECOND_WIDGET_ID, previousHike.id)
        val harness = createWidgetHarness(
            repository = FakeHikeRepository(listOf(previousHike, chosenHike)),
            installedWidgetPins = {
                setOfNotNull(pins.pinnedHikeId(WIDGET_ID), pins.pinnedHikeId(SECOND_WIDGET_ID))
            },
            snapshotStore = snapshotStore,
            coordinatorStore = gatedStore
        )
        val configurator = TrailWidgetConfigurator(harness.coordinator, pins, StandardTestDispatcher(testScheduler))
        harness.coordinator.start()
        runCurrent()
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNotNull()
        gateWrites = true
        val result = async { configurator.apply(SECOND_WIDGET_ID, chosenHike.id) }
        runCurrent()
        assertThat(reachedWrite.isCompleted).isTrue()

        whileWaiting(harness.repository)
        resumeWrite.complete(Unit)
        assertThat(result.await()).isEqualTo(expectSuccess)
        harness.coordinator.onInstalledWidgetsChanged()
        runCurrent()
        return harness
    }

    @Test
    fun pinWaitsForTheLibraryListAtStartupAndAgainAfterAnImport() = runTest {
        val firstList = CompletableDeferred<Unit>()
        val importedList = CompletableDeferred<Unit>()
        val repository = FakeHikeRepository(listOf(previousHike))
        val harness = createWidgetHarness(
            repository = repository,
            installedWidgetPins = { emptySet() },
            snapshotStore = snapshotStore,
            coordinatorRepository = object : HikeRepository by repository {
                override val hikes = repository.hikes.onEach { summaries ->
                    if (summaries.any { it.id == chosenHike.id }) importedList.await() else firstList.await()
                }
            }
        )
        val configurator = TrailWidgetConfigurator(harness.coordinator, pins, StandardTestDispatcher(testScheduler))
        harness.coordinator.start()
        val atStart = async { configurator.apply(WIDGET_ID, previousHike.id) }
        runCurrent()
        assertThat(atStart.isCompleted).isFalse()
        firstList.complete(Unit)
        assertThat(atStart.await()).isTrue()

        repository.restoreHikeForTest(chosenHike)
        val afterImport = async { configurator.apply(WIDGET_ID, chosenHike.id) }
        runCurrent()
        assertThat(afterImport.isCompleted).isFalse()
        importedList.complete(Unit)
        assertThat(afterImport.await()).isTrue()
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)?.title).isEqualTo(chosenHike.title)
    }

    @Test
    fun temporaryLibraryCannotOverwriteAKeptSnapshot() = runTest {
        val kept = SharedTrailSnapshot.fromHike(chosenHike.copy(title = "Kept"), clock.nowEpochMillis())
        snapshotStore.savePinnedTrail(kept)
        val configurator = configurator(LibraryStorage { LibraryStorageState.TEMPORARY })

        assertThat(configurator.apply(WIDGET_ID, chosenHike.id)).isFalse()
        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isEqualTo(kept)
    }

    @Test
    fun withoutAWidgetIdOnlyTheSnapshotIsWritten() = runTest {
        val configurator = configurator()

        assertThat(configurator.apply(AppWidgetManager.INVALID_APPWIDGET_ID, chosenHike.id)).isTrue()

        assertThat(snapshotStore.loadPinnedTrail(chosenHike.id)).isNotNull()
        assertThat(pins.redrawnWidgetIds()).isEmpty()
    }

    private suspend fun TrailWidgetConfigurator.pinAndPause(): SharedTrailSnapshot {
        assertThat(apply(WIDGET_ID, chosenHike.id)).isTrue()
        val now = clock.nowEpochMillis()
        val paused = SharedTrailSnapshot.fromHike(
            hike = chosenHike,
            updatedAtEpochMillis = now,
            liveFix = SharedTrailSnapshot.LiveFix(chosenHike.route.first().coordinate, 0.0, 0.0, now - 1_000L),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.4,
                activeSeconds = 600.0,
                startedAtEpochMillis = now - 600_000L,
                direction = TrailWalkDirection.TOWARDS_END
            )
        )
        snapshotStore.savePinnedTrail(paused)
        clock.advanceBy(Duration.ofMinutes(5))
        return paused
    }

    private fun TestScope.configurator(storage: LibraryStorage = LibraryStorage.Durable): TrailWidgetConfigurator {
        val harness = createWidgetHarness(
            repository = FakeHikeRepository(initialHikes = listOf(previousHike, chosenHike)),
            installedWidgetPins = { emptySet() },
            snapshotStore = snapshotStore,
            clock = clock,
            libraryStorage = storage
        )
        harness.coordinator.start()
        runCurrent()
        return TrailWidgetConfigurator(harness.coordinator, pins, StandardTestDispatcher(testScheduler))
    }

    private fun hike(id: String, title: String) = Hike(
        id = HikeId(id),
        title = title,
        dateEpochMillis = 1_750_000_000_000L,
        distanceMeters = 4_200.0,
        tintHex = "#34C759FF",
        route = listOf(
            RouteCoordinate(47.630, 12.860, elevationMeters = 530.0),
            RouteCoordinate(47.640, 12.870, elevationMeters = 700.0)
        )
    )

    private companion object {
        const val WIDGET_ID = 42
        const val SECOND_WIDGET_ID = 43
    }
}
