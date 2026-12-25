package app.openhikes.recording

import android.content.Context
import android.os.Looper
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.SeededPhotoGenerator
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.di.DatabaseModule
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingKeptException
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * A hike kept on a launch that could not open the library, against the library itself (Room, the
 * real repository): saved again from its journal after a crash between the save and the journal's
 * deletion, it is still one hike, with the hiker's rename; a journal marked saved never brings back
 * a hike the hiker deleted; and the GPX file shared while it was kept is the file the saved hike
 * exports.
 */
@HiltAndroidTest
@UninstallModules(DatabaseModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class)
class KeptRecordingLibraryTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var recordingController: RecordingController

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Inject
    lateinit var locationFeed: FakeLocationFeed

    @Inject
    lateinit var clock: TestClock

    @Inject
    @RecordingJournalDir
    lateinit var journalDir: File

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    @Before
    fun setUp() {
        libraryState = LibraryStorageState.TEMPORARY
        hiltRule.inject()
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
    }

    @After
    fun tearDown() {
        journalDir.deleteRecursively()
    }

    @Test
    fun aKeptHikeSavedAgainAfterACrashIsStillOneHikeWithTheHikersRename(): Unit = runBlocking {
        val hikeId = keepAHike()
        val kept = journalFiles()

        saveOnALaunchThatOpensTheLibrary()
        assertThat(hikeRepository.renameHike(hikeId, RENAMED).isSuccess).isTrue()
        // The process ended after the save, before the journal was marked or deleted.
        kept.restore()
        recordingController.recoverOpenSession()

        val hikes = hikeRepository.hikes.first()
        assertThat(hikes.map { it.id }).containsExactly(hikeId)
        assertThat(hikes.single().displayTitle).isEqualTo(RENAMED)
        assertThat(journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
    }

    @Test
    fun aJournalMarkedSavedNeverBringsBackAHikeTheHikerDeleted(): Unit = runBlocking {
        val hikeId = keepAHike()
        val kept = journalFiles()

        saveOnALaunchThatOpensTheLibrary()
        // The save marked the journal, and its deletion then failed.
        kept.restore()
        TrackJournal(journalDir, clock, ioDispatcher).markSaved(hikeId.value)
        assertThat(hikeRepository.deleteHike(hikeId).isSuccess).isTrue()

        recordingController.recoverOpenSession()

        assertThat(hikeRepository.hikes.first()).isEmpty()
        assertThat(hikeRepository.observeHike(hikeId).first()).isNull()
        assertThat(recordingController.state.value.keptRecording).isNull()
        assertThat(journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
    }

    @Test
    fun aKeptHikeSharesTheGpxFileItsSavedHikeExports(): Unit = runBlocking {
        val hikeId = keepAHike()
        val shared = hikeRepository.prepareGpxShareFile(recordingController.exportKeptRecording().getOrThrow())
            .getOrThrow()
        val sharedXml = shared.file.readText()
        assertThat(recordingController.state.value.keptRecording?.sessionId).isEqualTo(hikeId.value)

        saveOnALaunchThatOpensTheLibrary()
        val exported = hikeRepository.prepareShareFile(hikeId, HikeExportFormat.GPX).getOrThrow()

        assertThat(sharedXml).isEqualTo(exported.file.readText())
        assertThat(shared.displayName).isEqualTo(exported.displayName)
        assertThat(shared.mimeType).isEqualTo(exported.mimeType)
        assertThat(sharedXml).contains("<name>$HIKE_NAME</name>")
    }

    @Test
    fun aKeptHikeSharesEditedPlacesAndKeepsItsPhotoForTheLaterSave(): Unit = runBlocking {
        libraryState = LibraryStorageState.DURABLE
        val hikeId = recordAHike()
        val place = TrailPoint(id = "ridge", hikeId = hikeId, coordinate = RIDGE, name = "Ridge")
        assertThat(hikeRepository.addPlace(hikeId, place).getOrThrow()).isTrue()
        assertThat(hikeRepository.addPlace(hikeId, place.copy(id = "old", name = "Old stop")).getOrThrow()).isTrue()
        hikeRepository.removePlace(hikeId, "old").getOrThrow()
        val photo = hikeRepository.addCameraPhoto(
            hikeId = hikeId,
            rawBytes = SeededPhotoGenerator.generateJpeg(1),
            capturedAtEpochMillis = clock.nowEpochMillis(),
            coordinate = RIDGE,
            placeId = place.id,
            saveToSystemLibrary = false
        ).getOrThrow()
        assertThat(
            hikeRepository.editPlace(hikeId, place.id, "Ridge View", TrailPlaceSymbol.VIEWPOINT, "Windy", RIDGE)
                .getOrThrow()
        ).isTrue()

        libraryState = LibraryStorageState.TEMPORARY
        assertThat(hikeRepository.removePlace(hikeId, place.id).isFailure).isTrue()
        assertThat(stopAndKeepAHike()).isEqualTo(hikeId)
        recordingController.recoverOpenSession()
        assertThat(recordingController.state.value.keptRecording?.summary?.placesAvailable).isTrue()
        val shared = recordingController.exportKeptRecording().getOrThrow()
        assertThat(Regex("<wpt ").findAll(shared.xml).count()).isEqualTo(1)
        assertThat(shared.xml).contains("<wpt lat=\"47.7190000\" lon=\"12.8317700\">")
        assertThat(shared.xml).contains("<name>Ridge View</name>")
        assertThat(shared.xml).contains("<desc>Windy</desc>")
        assertThat(shared.xml).contains("<sym>Viewpoint</sym>")
        assertThat(shared.xml).doesNotContain("Old stop")
        assertThat(shared.xml).doesNotContain("<name>Photo</name>")

        saveOnALaunchThatOpensTheLibrary()
        val saved = checkNotNull(hikeRepository.observeHike(hikeId).first())
        assertThat(saved.places.map { it.name }).containsExactly("Ridge View")
        assertThat(saved.photos.map { it.id }).containsExactly(photo.id)
        val exported = hikeRepository.prepareShareFile(hikeId, HikeExportFormat.GPX).getOrThrow()
        assertThat(exported.file.readText()).contains("<name>Photo</name>")
    }

    @Test
    fun aPlaceCannotBeDeletedWhenItsWaypointSnapshotCannotBeInvalidated(): Unit = runBlocking {
        libraryState = LibraryStorageState.DURABLE
        val hikeId = recordAHike()
        val place = TrailPoint(id = "ridge", hikeId = hikeId, coordinate = RIDGE, name = "Ridge")
        assertThat(hikeRepository.addPlace(hikeId, place).getOrThrow()).isTrue()
        // A nonempty directory prevents clearing the snapshot’s scratch path, even as the file owner.
        val blocked = File(journalDir, "recording-places.json.tmp").apply { mkdir() }
        File(blocked, "blocker").writeText("block")

        assertThat(hikeRepository.removePlace(hikeId, place.id).isFailure).isTrue()
        check(blocked.deleteRecursively())
        assertThat(checkNotNull(hikeRepository.observeHike(hikeId).first()).places.map { it.id })
            .containsExactly(place.id)

        libraryState = LibraryStorageState.TEMPORARY
        stopAndKeepAHike()
        assertThat(recordingController.exportKeptRecording().getOrThrow().xml).contains("<name>Ridge</name>")
    }

    @Test
    fun aSnapshotThatBecomesUnreadableAfterRecoveryUpdatesTheShareWarning(): Unit = runBlocking {
        keepAHike()
        assertThat(recordingController.state.value.keptRecording?.summary?.placesAvailable).isTrue()
        File(journalDir, "recording-places.json").writeText("unreadable")

        val shared = recordingController.exportKeptRecording().getOrThrow()
        assertThat(shared.xml).contains("<trkpt ")
        assertThat(shared.xml).doesNotContain("<wpt ")
        assertThat(recordingController.state.value.keptRecording?.summary?.placesAvailable).isFalse()
    }

    /** Stops a hike on a launch that cannot open the library. */
    private suspend fun keepAHike(): HikeId {
        recordAHike()
        val hikeId = stopAndKeepAHike()
        assertThat(hikeRepository.hikes.first()).isEmpty()
        return hikeId
    }

    private suspend fun recordAHike(): HikeId {
        recordingController.start()
        walk(47.71842, 47.71900, 47.71960)
        recordingController.pause()
        clock.advanceBy(Duration.ofMinutes(3))
        recordingController.resume()
        walk(47.72100, 47.72160, 47.72220)
        return HikeId(checkNotNull(recordingController.state.value.sessionId))
    }

    private suspend fun stopAndKeepAHike(): HikeId {
        val stop = recordingController.stop(customName = HIKE_NAME, offeredTitle = "Morning Hike")
        val sessionId = (stop.exceptionOrNull() as RecordingKeptException).sessionId
        clock.advanceBy(Duration.ofHours(1))
        return HikeId(sessionId)
    }

    private suspend fun saveOnALaunchThatOpensTheLibrary() {
        libraryState = LibraryStorageState.DURABLE
        recordingController.recoverOpenSession()
        assertThat(hikeRepository.hikes.first()).hasSize(1)
        assertThat(journalDir.listFiles().orEmpty().filter { it.isFile }).isEmpty()
    }

    /** Fixes ten seconds apart, each handled before the next. */
    private suspend fun walk(vararg latitudes: Double) {
        latitudes.forEach { latitude ->
            val handled = recordingController.stats.value.pointCount + 1
            locationFeed.emitFix(
                LocationFix(
                    latitude = latitude,
                    longitude = 12.83177,
                    timestampEpochMillis = clock.nowEpochMillis(),
                    horizontalAccuracyMeters = 4.0,
                    elevationMeters = 540.0,
                    verticalAccuracyMeters = 3.0,
                    speedMps = 1.4
                )
            )
            idleUntil { recordingController.stats.value.pointCount == handled }
            clock.advanceBy(Duration.ofSeconds(10))
        }
        recordingController.flushJournal()
    }

    private fun idleUntil(condition: () -> Boolean) {
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_TIMEOUT_SECONDS)
        while (!condition() && System.nanoTime() < deadlineNanos) {
            looper.idle()
        }
        assertThat(condition()).isTrue()
    }

    private fun journalFiles(): JournalFiles = JournalFiles(
        journalDir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(journalDir).path to it.readBytes() }
    )

    private inner class JournalFiles(private val files: Map<String, ByteArray>) {
        fun restore() = files.forEach { (path, bytes) ->
            File(journalDir, path).apply { parentFile?.mkdirs() }.writeBytes(bytes)
        }
    }

    /** The library in memory, with the storage state this test sets for the launch under way. */
    @Module
    @InstallIn(SingletonComponent::class)
    object LaunchLibraryModule {
        @Provides
        @Singleton
        fun provideDatabases(@ApplicationContext context: Context): OpenHikesDatabases =
            OpenHikesDatabases.inMemory(context)

        @Provides
        fun provideDatabase(databases: OpenHikesDatabases): OpenHikesDatabase = databases.portable

        @Provides
        fun provideLocalDatabase(databases: OpenHikesDatabases): OpenHikesLocalDatabase = databases.local

        @Provides
        fun provideLibraryStorage(): LibraryStorage = LibraryStorage { libraryState }
    }

    private companion object {
        const val HIKE_NAME = "Ridge Loop"
        const val RENAMED = "Ridge Loop with Lake"
        const val WAIT_TIMEOUT_SECONDS = 5L
        val RIDGE = GeoCoordinate(47.71900, 12.83177)

        @Volatile
        var libraryState: LibraryStorageState = LibraryStorageState.TEMPORARY
    }
}
