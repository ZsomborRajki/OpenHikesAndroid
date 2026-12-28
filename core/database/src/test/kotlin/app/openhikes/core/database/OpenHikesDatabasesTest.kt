package app.openhikes.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.RoomDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.model.RouteLinePattern
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Opens the library the way a release build does, over files a phone may already hold, and checks
 * that no file it cannot open is ever dropped: the hikes in it are still there afterwards.
 */
@RunWith(RobolectricTestRunner::class)
class OpenHikesDatabasesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val portableFile: File = context.getDatabasePath(PORTABLE_NAME)
    private val localFile = File(context.noBackupFilesDir, LOCAL_NAME)
    private val libraries = mutableListOf<OpenHikesDatabases>()

    @get:Rule
    val portableHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        OpenHikesDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @get:Rule
    val localHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        OpenHikesLocalDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @After
    fun closeLibraries() {
        closeAll()
    }

    @Test
    fun firstLaunchCreatesBothDatabasesEvenWhenLocalIsAskedFirst() = runTest {
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.local.hikeLocalStateDao().getAll()).isEmpty()
        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        closeAll()
        assertThat(readVersion(portableFile)).isEqualTo(currentPortableVersion())
        assertThat(readVersion(localFile)).isEqualTo(currentLocalVersion())
    }

    @Test
    fun interruptedFirstCreationCanFinishWithOnlyAZeroBytePortableFile() = runTest {
        check(portableFile.createNewFile())
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        closeAll()
        assertThat(readVersion(portableFile)).isEqualTo(currentPortableVersion())
        assertThat(readVersion(localFile)).isEqualTo(currentLocalVersion())
    }

    @Test
    fun killedFirstSchemaTransactionCanFinishWithItsEmptyTruncateJournal() = runTest {
        assertFirstCreationFinishes(firstJournal())
    }

    @Test
    fun killedFirstCommitCanFinishAfterSyncingItsJournalHeader() = runTest {
        assertFirstCreationFinishes(syncedJournal(records = 0))
    }

    @Test
    fun killedFirstCommitCanFinishWithAReadToEofHeaderAndNoRecords() = runTest {
        assertFirstCreationFinishes(syncedJournal(records = -1))
    }

    private suspend fun TestScope.assertFirstCreationFinishes(header: ByteArray) {
        check(portableFile.createNewFile())
        File(portableFile.path + "-journal").writeBytes(header)

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        closeAll()
        assertThat(readVersion(portableFile)).isEqualTo(currentPortableVersion())
        assertThat(readVersion(localFile)).isEqualTo(currentLocalVersion())
    }

    @Test
    fun previousPagesRecordsAndMalformedJournalsAreKept() = runTest {
        check(portableFile.createNewFile())
        val journal = File(portableFile.path + "-journal")
        val cases = listOf(
            ByteBuffer.wrap(firstJournal()).putInt(16, 5).array(),
            ByteBuffer.wrap(syncedJournal(-1)).putInt(16, 5).array(),
            ByteBuffer.wrap(firstJournal()).putInt(8, -1).array(),
            ByteBuffer.wrap(syncedJournal(0)).putLong(0, 1L).array(),
            syncedJournal(1),
            syncedJournal(-2),
            syncedJournal(-1) + ByteArray(4104),
            syncedJournal(0).copyOf(512)
        )
        for (previous in cases) {
            journal.writeBytes(previous)
            val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

            assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
            assertThat(library.storage.canRecoverCorruption()).isTrue()
            closeAll()
            assertThat(journal.readBytes()).isEqualTo(previous)
            assertThat(portableFile.readBytes()).isEmpty()
        }
    }

    // Captured after PRAGMA journal_mode=TRUNCATE, BEGIN EXCLUSIVE, CREATE TABLE items(id INTEGER
    // PRIMARY KEY), PRAGMA user_version=9 on an empty SQLite database, before COMMIT.
    private fun firstJournal(): ByteArray = ByteBuffer.allocate(512)
        .putInt(12, 0xbac45035.toInt())
        .putInt(20, 512)
        .putInt(24, 4096)
        .array()

    // SQLite's header during COMMIT, immediately before the first write to the main database.
    private fun syncedJournal(records: Int): ByteArray = ByteBuffer.allocate(4096)
        .putLong(0, 0xd9d505f920a163d7uL.toLong())
        .putInt(8, records)
        .putInt(12, 0xbac45035.toInt())
        .putInt(20, 4096)
        .putInt(24, 4096)
        .array()

    @Test
    fun successfulInitializationIsRememberedEvenIfBothDatabasesVanish() = runTest {
        val first = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)
        assertThat(first.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        closeAll()
        check(SQLiteDatabase.deleteDatabase(portableFile))
        check(SQLiteDatabase.deleteDatabase(localFile))
        File(portableFile.path + "-journal").writeBytes(syncedJournal(0))

        val next = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(next.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(next.storage.canRecoverCorruption()).isTrue()
        assertThat(portableFile.exists()).isFalse()
        assertThat(localFile.exists()).isFalse()
    }

    @Test
    fun savedLinesAloneIdentifyAnOlderLibraryBeforeMarkersExisted() = runTest {
        val lines = File(context.noBackupFilesDir, LibraryStorage.LINE_DIRECTORY_NAME)
        lines.mkdirs()
        val line = lines.resolve("original.line").apply { writeText("route") }
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isTrue()
        assertThat(line.readText()).isEqualTo("route")
    }

    @Test
    fun interruptedCreationAfterThePortableDatabaseCanStillCreateItsLocalPeer() = runTest {
        portableHelper.createDatabase(PORTABLE_NAME, OpenHikesMigrations.PORTABLE_FROZEN_VERSION).close()
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        closeAll()
        assertThat(readVersion(localFile)).isEqualTo(currentLocalVersion())
    }

    @Test
    fun survivingWriteAheadLogIsKeptWhenBothMainFilesAreEmpty() = runTest {
        check(portableFile.createNewFile())
        check(localFile.createNewFile())
        val log = File(portableFile.path + "-wal")
        log.writeText("remaining pages")
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isTrue()
        assertThat(log.readText()).isEqualTo("remaining pages")
        assertThat(portableFile.readBytes()).isEmpty()
        assertThat(localFile.readBytes()).isEmpty()
    }

    @Test
    fun missingPortableFileBesideLocalStateIsNotRecreatedEvenOnALocalRead() = runTest {
        writeFrozenLibrary()
        check(portableFile.delete())
        val before = localFile.readBytes()
        val journal = File(localFile.path + "-journal").apply { writeBytes(byteArrayOf()) }
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.local.hikeLocalStateDao().getAll()).isEmpty()
        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isTrue()
        assertThat(portableFile.exists()).isFalse()
        assertThat(localFile.readBytes()).isEqualTo(before)
        assertThat(journal.readBytes()).isEmpty()
        assertThat(File(localFile.path + "-wal").exists()).isFalse()
        assertThat(File(localFile.path + "-shm").exists()).isFalse()
    }

    @Test
    fun photosAloneAreEvidenceEvenWhenBothDatabaseFilesAreGone() = runTest {
        val photos = File(context.noBackupFilesDir, LibraryStorage.PHOTO_DIRECTORY_NAME)
        photos.mkdirs()
        photos.resolve("original.jpeg").writeBytes(byteArrayOf(1))
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isTrue()
        assertThat(portableFile.exists()).isFalse()
        assertThat(localFile.exists()).isFalse()
    }

    @Test
    fun zeroBytePortableFileCannotAuthorizeRecoveryOverANewerLocalDatabase() = runTest {
        writeFrozenLibrary(localVersionOnDisk = currentLocalVersion() + 1)
        portableFile.writeBytes(byteArrayOf())
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isFalse()
        assertThat(portableFile.readBytes()).isEmpty()
    }

    @Test
    fun aReleaseBuildOpensALibraryFromTheFrozenVersionWithItsHikes() = runTest {
        writeFrozenLibrary()

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        assertThat(library.portable.hikeDao().getHikeById(FrozenLibraryRows.HIKE_ID)?.title)
            .isEqualTo(FrozenLibraryRows.HIKE_TITLE)
        assertThat(library.portable.hikeWalkDao().getByHikeId(FrozenLibraryRows.HIKE_ID)).hasSize(1)
        assertThat(library.local.hikeLocalStateDao().getByHikeId(FrozenLibraryRows.HIKE_ID)?.climbMeters)
            .isEqualTo(FrozenLibraryRows.CLIMB_METERS)
    }

    @Test
    fun aReleaseBuildKeepsAnOlderFileItHasNoMigrationFor() = runTest {
        val olderVersion = OpenHikesMigrations.PORTABLE_FROZEN_VERSION - 1
        writeFrozenLibrary(portableVersionOnDisk = olderVersion)

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isFalse()
        assertThat(library.portable.hikeDao().getHikeById(FrozenLibraryRows.HIKE_ID)).isNull()
        closeAll()
        assertThat(readHikeFile(portableFile)).isEqualTo(HikeFile(olderVersion, listOf(FrozenLibraryRows.HIKE_TITLE)))
    }

    @Test
    fun aReleaseBuildKeepsANewerFileItCannotRead() = runTest {
        val newerVersion = currentPortableVersion() + 1
        writeFrozenLibrary(portableVersionOnDisk = newerVersion)

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isFalse()
        closeAll()
        assertThat(readHikeFile(portableFile)).isEqualTo(HikeFile(newerVersion, listOf(FrozenLibraryRows.HIKE_TITLE)))
    }

    @Test
    fun aReleaseBuildKeepsAFileWhoseCheckFailsWithASqliteError() = runTest {
        writeFrozenLibrary()
        // Room reads its identity hash from this table as it opens; without the column, the read
        // fails with a SQLite error, which a helper allowed to lose data recovers from by deleting.
        SQLiteDatabase.openDatabase(portableFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("DROP TABLE room_master_table")
            database.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY)")
        }

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isFalse()
        closeAll()
        assertThat(readHikeFile(portableFile).titles).containsExactly(FrozenLibraryRows.HIKE_TITLE)
    }

    @Test
    fun aReleaseBuildKeepsAFileSqliteReportsCorrupt() = runTest {
        writeFrozenLibrary()
        // A damaged header is a corrupt database to SQLite, whose report the framework helper
        // answers by deleting the file and opening a new, empty one in its place.
        RandomAccessFile(portableFile, "rw").use { file -> file.write(ByteArray(HEADER_BYTES) { 0x5A }) }
        val damaged = portableFile.readBytes()

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isTrue()
        assertThat(library.portable.hikeDao().getHikeById(FrozenLibraryRows.HIKE_ID)).isNull()
        closeAll()
        assertThat(portableFile.readBytes()).isEqualTo(damaged)
        // The healthy file opened, and was brought up to this build's version as it did.
        assertThat(readVersion(localFile)).isEqualTo(currentLocalVersion())
    }

    @Test
    fun corruptionDoesNotAuthorizeRecoveryIfTheOtherDatabaseWasWrittenByANewerApp() = runTest {
        writeFrozenLibrary(localVersionOnDisk = currentLocalVersion() + 1)
        RandomAccessFile(portableFile, "rw").use { file -> file.write(ByteArray(HEADER_BYTES) { 0x5A }) }

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isFalse()
    }

    @Test
    fun openingACorruptPortableFileDoesNotCreateAMissingLocalFile() = runTest {
        writeFrozenLibrary()
        check(localFile.delete())
        RandomAccessFile(portableFile, "rw").use { file -> file.write(ByteArray(HEADER_BYTES) { 0x5A }) }

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isTrue()
        assertThat(localFile.exists()).isFalse()
    }

    @Test
    fun openingACorruptLocalFileDoesNotCreateAMissingPortableFile() = runTest {
        writeFrozenLibrary()
        check(portableFile.delete())
        RandomAccessFile(localFile, "rw").use { file -> file.write(ByteArray(HEADER_BYTES) { 0x5A }) }

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(library.storage.canRecoverCorruption()).isTrue()
        assertThat(portableFile.exists()).isFalse()
    }

    @Test
    fun bothDatabasesGoToTemporaryStorageWhenEitherCannotOpen() = runTest {
        val olderLocalVersion = OpenHikesMigrations.LOCAL_FROZEN_VERSION - 1
        writeFrozenLibrary(localVersionOnDisk = olderLocalVersion)

        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        // The portable file opens, but only beside a device-local one: its hikes are out of reach
        // this launch rather than read against an empty device-local stand-in.
        assertThat(library.portable.hikeDao().getHikeById(FrozenLibraryRows.HIKE_ID)).isNull()
        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        // Opened on disk first and then set aside, the portable stand-in still tells its observers.
        library.portable.hikeDao().observeAllHikes().test {
            assertThat(awaitItem()).isEmpty()
            library.portable.hikeDao().insertHike(hikeEntity(id = "this-launch", title = "Saved This Launch"))
            assertThat(awaitItem().map { it.title }).containsExactly("Saved This Launch")
            cancelAndIgnoreRemainingEvents()
        }
        closeAll()
        assertThat(readHikeFile(portableFile).titles).containsExactly(FrozenLibraryRows.HIKE_TITLE)
        assertThat(readVersion(localFile)).isEqualTo(olderLocalVersion)
    }

    @Test
    fun temporaryStorageTakesTheLaunchesWritesAndLeavesTheFileAlone() = runTest {
        val olderVersion = OpenHikesMigrations.PORTABLE_FROZEN_VERSION - 1
        writeFrozenLibrary(portableVersionOnDisk = olderVersion)
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE)

        library.portable.hikeDao().insertHike(hikeEntity(id = "this-launch", title = "Saved This Launch"))

        assertThat(library.portable.hikeDao().observeAllHikes().first().map { it.title })
            .containsExactly("Saved This Launch")
        closeAll()
        assertThat(readHikeFile(portableFile)).isEqualTo(HikeFile(olderVersion, listOf(FrozenLibraryRows.HIKE_TITLE)))
    }

    /** Whether the databases still open on a full phone depends on the space their logs left behind. */
    @Test
    fun aFullPhoneIsToldAsLongAsItIsFullWhetherOrNotTheLibraryOpened() = runTest {
        writeFrozenLibrary()
        var usableBytes = 0L
        val library = openLibrary(MigrationPolicy.KEEP_UNMIGRATABLE) { usableBytes }

        assertThat(library.storage.isPhoneFull()).isTrue()
        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.DURABLE)

        usableBytes = PLENTY_OF_BYTES
        assertThat(library.storage.isPhoneFull()).isFalse()
    }

    @Test
    fun aDebugBuildDropsAFileItHasNoMigrationFor() = runTest {
        writeFrozenLibrary(portableVersionOnDisk = OpenHikesMigrations.PORTABLE_FROZEN_VERSION - 1)

        val library = openLibrary(MigrationPolicy.DROP_UNMIGRATABLE)

        assertThat(library.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        assertThat(library.portable.hikeDao().getHikeById(FrozenLibraryRows.HIKE_ID)).isNull()
        closeAll()
        assertThat(readHikeFile(portableFile)).isEqualTo(HikeFile(currentPortableVersion(), emptyList()))
    }

    private fun writeFrozenLibrary(
        portableVersionOnDisk: Int = OpenHikesMigrations.PORTABLE_FROZEN_VERSION,
        localVersionOnDisk: Int = OpenHikesMigrations.LOCAL_FROZEN_VERSION
    ) {
        portableHelper.createDatabase(PORTABLE_NAME, OpenHikesMigrations.PORTABLE_FROZEN_VERSION).apply {
            execSQL(FrozenLibraryRows.INSERT_HIKE)
            execSQL(FrozenLibraryRows.INSERT_WALK)
            version = portableVersionOnDisk
            close()
        }
        localHelper.createDatabase(localFile.path, OpenHikesMigrations.LOCAL_FROZEN_VERSION).apply {
            execSQL(FrozenLibraryRows.INSERT_LOCAL_STATE)
            version = localVersionOnDisk
            close()
        }
    }

    private fun TestScope.openLibrary(
        policy: MigrationPolicy,
        usableBytes: () -> Long = { PLENTY_OF_BYTES }
    ): OpenHikesDatabases = OpenHikesDatabases.onDisk(
        context = context,
        policy = policy,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        portableName = PORTABLE_NAME,
        localPath = localFile.path,
        usableBytes = usableBytes
    ).also(libraries::add)

    private fun closeAll() {
        libraries.forEach { library ->
            library.portable.close()
            library.local.close()
        }
        libraries.clear()
    }

    private fun currentPortableVersion(): Int = currentVersion { it.portable }

    private fun currentLocalVersion(): Int = currentVersion { it.local }

    private fun currentVersion(of: (OpenHikesDatabases) -> RoomDatabase): Int =
        OpenHikesDatabases.inMemory(context).let { library ->
            try {
                of(library).openHelper.writableDatabase.version
            } finally {
                library.portable.close()
                library.local.close()
            }
        }

    private fun readHikeFile(file: File): HikeFile =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            val titles = database.rawQuery("SELECT title FROM hikes ORDER BY title", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            HikeFile(version = database.version, titles = titles)
        }

    private fun readVersion(file: File): Int =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }

    private fun hikeEntity(id: String, title: String) = HikeEntity(
        id = id,
        title = title,
        customName = null,
        distanceMeters = 1200.0,
        durationSeconds = 900.0,
        dateEpochMillis = 10_000L,
        tintHex = "#1B7F3B",
        routeWidthDp = 3.0,
        routeLinePatternId = RouteLinePattern.SOLID.id,
        routeBorderHex = "",
        isRecording = false,
        autoFollowEnabled = true,
        trackDescription = null,
        author = null,
        keywords = null,
        routePointCount = 0
    )

    /** What a database file on disk says about itself, read without Room. */
    private data class HikeFile(val version: Int, val titles: List<String>)

    private companion object {
        const val PLENTY_OF_BYTES = 1_000_000_000L
        const val PORTABLE_NAME = "openhikes_portable.db"
        const val LOCAL_NAME = "openhikes_local.db"

        /** The first part of SQLite's file header, its magic string included. */
        const val HEADER_BYTES = 16
    }
}
