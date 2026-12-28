package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test

class FileWidgetSnapshotStoreTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("widget-store-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun selectedAndPinnedTrailsPersistAndPruneSafelyEvenWithSpecialCharactersInId() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileWidgetSnapshotStore(rootDir = tempDir, ioDispatcher = dispatcher)
        val selected = trailSnapshot(HikeId("hike-selected"), "Selected Trail")
        val pinnedSpecial = trailSnapshot(HikeId("../escape/hike:1"), "Pinned Trail")
        val stalePinned = trailSnapshot(HikeId("deleted-hike"), "Deleted Trail")

        store.saveSelectedTrail(selected)
        store.savePinnedTrail(pinnedSpecial)
        store.savePinnedTrail(stalePinned)

        assertThat(store.loadSelectedTrail()).isEqualTo(selected)
        assertThat(store.loadPinnedTrail(pinnedSpecial.hikeId)).isEqualTo(pinnedSpecial)
        assertThat(store.listPinnedHikeIds()).containsExactly(pinnedSpecial.hikeId, stalePinned.hikeId)

        // Verify pinned files stay inside pinned/ without path traversal.
        val pinnedDir = File(tempDir, "pinned")
        assertThat(pinnedDir.listFiles()?.all { it.parentFile == pinnedDir }).isTrue()

        store.prunePinnedTrails(setOf(pinnedSpecial.hikeId))
        assertThat(store.loadPinnedTrail(stalePinned.hikeId)).isNull()
        assertThat(store.loadPinnedTrail(pinnedSpecial.hikeId)).isEqualTo(pinnedSpecial)

        store.clearSelectedTrail()
        assertThat(store.loadSelectedTrail()).isNull()
    }

    @Test
    fun pruningThePreviousSelectionBeforeOrAfterAWriteKeepsTheNewTrailOnDisk() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileWidgetSnapshotStore(tempDir, dispatcher)
        val previous = trailSnapshot(HikeId("a"), "Previous")
        val next = trailSnapshot(HikeId("b"), "Next")

        store.saveSelectedTrail(previous)
        assertThat(store.clearSelectedTrail(previous.hikeId)).isTrue()
        assertThat(store.loadSelectedTrail()).isNull()
        store.saveSelectedTrail(next)
        assertThat(FileWidgetSnapshotStore(tempDir, dispatcher).loadSelectedTrail()).isEqualTo(next)

        store.saveSelectedTrail(previous)
        store.updateSelectedTrail { next }
        val version = store.snapshotVersion.value
        assertThat(store.clearSelectedTrail(previous.hikeId)).isFalse()
        assertThat(store.snapshotVersion.value).isEqualTo(version)
        assertThat(FileWidgetSnapshotStore(tempDir, dispatcher).loadSelectedTrail()).isEqualTo(next)
    }

    @Test
    fun anUpdateOfAHikeWithNoPinnedSnapshotIsToldSoAndDecidesWhetherItGetsOne() = runTest {
        val store = FileWidgetSnapshotStore(rootDir = tempDir, ioDispatcher = StandardTestDispatcher(testScheduler))
        val snapshot = trailSnapshot(HikeId("hike-1"), "Restored Trail")

        assertThat(store.updatePinnedTrail(snapshot.hikeId) { current -> current }).isFalse()
        assertThat(store.updatePinnedTrail(HikeId("hike-2")) { snapshot }).isFalse()
        assertThat(store.listPinnedHikeIds()).isEmpty()
        assertThat(store.snapshotVersion.value).isEqualTo(0L)

        assertThat(store.updatePinnedTrail(snapshot.hikeId) { current -> snapshot.takeIf { current == null } }).isTrue()
        assertThat(store.loadPinnedTrail(snapshot.hikeId)).isEqualTo(snapshot)
    }

    @Test
    fun clearRecordingWithSessionIdOnlyClearsMatchingSession() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileWidgetSnapshotStore(rootDir = tempDir, ioDispatcher = dispatcher)
        val sessionA = SharedRecordingSnapshot(
            sessionId = "session-a",
            startedAtEpochMillis = 1_750_000_000_000L,
            distanceMeters = 900.0,
            pointCount = 14,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.631, 12.861)),
            updatedAtEpochMillis = 1_750_000_100_000L
        )
        store.saveRecording(sessionA)

        store.clearRecording(sessionId = "session-other")
        assertThat(store.loadRecording()).isEqualTo(sessionA)

        store.clearRecording(sessionId = "session-a")
        assertThat(store.loadRecording()).isNull()
    }

    @Test
    fun weatherRoundTripsAndClearsCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileWidgetSnapshotStore(rootDir = tempDir, ioDispatcher = dispatcher)
        val reading = checkNotNull(
            SharedWeatherReading.create(
                temperatureCelsius = 14.2,
                capturedAtEpochMillis = 1_750_000_000_000L,
                subject = SharedWeatherReading.Subject.Hiker
            )
        )

        store.saveWeather(reading)
        assertThat(store.loadWeather()).isEqualTo(reading)

        store.clearWeather()
        assertThat(store.loadWeather()).isNull()
    }

    @Test
    fun failedPinnedWriteKeepsEarlierSnapshotAndVersionUntilRetrySucceeds() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileWidgetSnapshotStore(rootDir = tempDir, ioDispatcher = dispatcher)
        val original = trailSnapshot(HikeId("hike-1"), "Original Title")
        val updated = original.copy(title = "Updated Title")
        assertThat(store.savePinnedTrail(original).isSuccess).isTrue()
        val versionBeforeFailure = store.snapshotVersion.value
        // A directory where the write’s temp file belongs makes the next write fail on disk.
        val pinnedFile = checkNotNull(File(tempDir, "pinned").listFiles()).single()
        val blocker = File(pinnedFile.parentFile, "${pinnedFile.name}.tmp")
        assertThat(blocker.mkdirs() && File(blocker, "child").createNewFile()).isTrue()

        val failed = store.savePinnedTrail(updated)

        assertThat(failed.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(store.snapshotVersion.value).isEqualTo(versionBeforeFailure)
        assertThat(store.loadPinnedTrail(original.hikeId)).isEqualTo(original)

        assertThat(blocker.deleteRecursively()).isTrue()
        assertThat(store.savePinnedTrail(updated).isSuccess).isTrue()
        assertThat(store.snapshotVersion.value).isEqualTo(versionBeforeFailure + 1)
        assertThat(store.loadPinnedTrail(original.hikeId)).isEqualTo(updated)
    }

    @Test
    fun failedFirstPinnedWriteLeavesNoSnapshotAndKeepsVersion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FileWidgetSnapshotStore(rootDir = tempDir, ioDispatcher = dispatcher)
        // A plain file where the pinned directory belongs means no pinned snapshot can be written.
        assertThat(File(tempDir, "pinned").createNewFile()).isTrue()
        val snapshot = trailSnapshot(HikeId("hike-1"), "Pinned Trail")

        val failed = store.savePinnedTrail(snapshot)

        assertThat(failed.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(store.snapshotVersion.value).isEqualTo(0L)
        assertThat(store.loadPinnedTrail(snapshot.hikeId)).isNull()
    }

    @Test
    fun anUpdateThatFailsOnDiskSaysSoAndKeepsTheVersion() = runTest {
        val store = FileWidgetSnapshotStore(rootDir = tempDir, ioDispatcher = StandardTestDispatcher(testScheduler))
        // Directories where the writes' temp files belong make each write fail on disk.
        assertThat(File(tempDir, "selected_trail.json.tmp/child").mkdirs()).isTrue()
        assertThat(File(tempDir, "pinned").createNewFile()).isTrue()
        val snapshot = trailSnapshot(HikeId("hike-1"), "Restored Trail")

        assertThat(store.updateSelectedTrail { snapshot }).isFalse()
        assertThat(store.updatePinnedTrail(snapshot.hikeId) { snapshot }).isFalse()

        assertThat(store.snapshotVersion.value).isEqualTo(0L)
    }

    private fun trailSnapshot(id: HikeId, title: String) = SharedTrailSnapshot(
        hikeId = id,
        title = title,
        tintHex = "#34C759FF",
        totalDistanceMeters = 4_200.0,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
        updatedAtEpochMillis = 1_750_000_000_000L
    )
}
