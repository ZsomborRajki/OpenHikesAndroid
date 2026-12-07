package app.openhikes.core.data

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import com.google.common.truth.Truth.assertThat
import java.io.File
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

    private fun trailSnapshot(id: HikeId, title: String) = SharedTrailSnapshot(
        hikeId = id,
        title = title,
        tintHex = "#34C759FF",
        totalDistanceMeters = 4_200.0,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
        updatedAtEpochMillis = 1_750_000_000_000L
    )
}
