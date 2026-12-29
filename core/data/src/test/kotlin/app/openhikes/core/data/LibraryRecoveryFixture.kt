package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPhoto
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriteResult
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.database.MigrationPolicy
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After

internal open class LibraryRecoveryFixture : RoomDriveFixture() {
    protected val context = ApplicationProvider.getApplicationContext<Context>()
    protected val portable = context.getDatabasePath(OpenHikesDatabases.PORTABLE_DB_NAME)
    protected val local = File(context.noBackupFilesDir, OpenHikesDatabases.LOCAL_DB_NAME)
    protected val photos = File(context.noBackupFilesDir, HikePhotoStore.DIRECTORY_NAME)
    protected val lines = File(context.noBackupFilesDir, KeptLibraryLines.DIRECTORY_NAME)
    protected val journal = File(context.noBackupFilesDir, "recording/recording.json")
    protected val fileIo = InMemoryLibraryArchiveFileIo()
    private val libraries = mutableListOf<OpenHikesDatabases>()

    @After
    fun closeLibraries() {
        libraries.forEach {
            it.portable.close()
            it.local.close()
        }
    }

    protected suspend fun TestScope.seedLibraryThenDamage(
        file: File,
        seedLocal: suspend (OpenHikesLocalDatabase) -> Unit = {}
    ) {
        val library = openLibrary()
        fileIo.documents[BACKUP_URI] = backup(hike("original", ORIGINAL_PHOTO_BYTES))
        assertThat(repository(library).restore(BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.Restored::class.java)
        seedLocal(library.local)
        closeThenDamage(library, file)
        journal.parentFile?.mkdirs()
        journal.writeText("kept synthetic recording")
    }

    protected fun TestScope.openLibrary(): OpenHikesDatabases = OpenHikesDatabases.onDisk(
        context,
        MigrationPolicy.KEEP_UNMIGRATABLE,
        StandardTestDispatcher(testScheduler)
    ).also(libraries::add)

    protected fun TestScope.repository(
        library: OpenHikesDatabases,
        documents: LibraryArchiveFileIo = fileIo
    ): DefaultLibraryBackupRepository {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val database = library.portable
        return DefaultLibraryBackupRepository(
            context = context,
            database = database,
            hikeDao = database.hikeDao(),
            trailPointDao = database.trailPointDao(),
            hikeWalkDao = database.hikeWalkDao(),
            hikePhotoDao = database.hikePhotoDao(),
            hikeLocalStateDao = library.local.hikeLocalStateDao(),
            photoStore = DiskHikePhotoStore(photos, dispatcher, dispatcher),
            fileIo = documents,
            clock = TestClock(0),
            applicationScope = this,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            libraryStorage = library.storage,
            recoveryDatabases = library,
            keptLines = KeptLibraryLines(lines, library.storage, dispatcher)
        )
    }

    protected suspend fun recover(repository: LibraryBackupRepository): LibraryRecoveryState {
        assertThat(repository.startRecovery(BACKUP_URI)).isTrue()
        return repository.recoveryState.first { it != LibraryRecoveryState.Restoring }
    }

    protected fun closeThenDamage(library: OpenHikesDatabases, file: File) {
        library.portable.close()
        library.local.close()
        libraries.remove(library)
        RandomAccessFile(file, "rw").use { it.write(ByteArray(16) { 0x5A }) }
    }

    protected fun hike(
        id: String,
        photo: ByteArray? = null,
        route: List<ArchivedRoutePoint> = listOf(ArchivedRoutePoint(1.0, 2.0), ArchivedRoutePoint(1.0, 2.001))
    ) = ArchivedHike(
        id = id,
        title = id,
        distanceMeters = 120.0,
        dateEpochMillis = 1000,
        route = route,
        photos = if (photo == null) {
            emptyList()
        } else {
            listOf(ArchivedPhoto(id = "photo", capturedAtEpochMillis = 1000, file = "photos/1.jpg"))
        }
    ) to photo

    protected fun backup(vararg hikes: Pair<ArchivedHike, ByteArray?>): ByteArray {
        val bytes = ByteArrayOutputStream()
        LibraryArchiveWriter(bytes).use { writer ->
            assertThat(writer.writeManifest(LibraryArchiveManifest(createdAtEpochMillis = 0, hikeCount = hikes.size)))
                .isNull()
            for ((hike, photo) in hikes) writer.writeHike(hike) { photo?.inputStream() }
            assertThat(writer.writeCompletion()).isInstanceOf(LibraryArchiveWriteResult.Completed::class.java)
        }
        return bytes.toByteArray()
    }

    protected companion object {
        const val BACKUP_URI = "content://picked/recovery.zip"
        val ORIGINAL_PHOTO_BYTES by lazy { SeededPhotoGenerator.generateJpeg(1) }
    }
}
