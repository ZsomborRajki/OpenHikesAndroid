package app.openhikes.core.database

import android.annotation.SuppressLint
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * The hike library's two Room databases, built together so that they open together (see
 * [LibraryOpening]), and the [LibraryStorage] that says where this launch keeps them.
 */
class OpenHikesDatabases private constructor(
    val portable: OpenHikesDatabase,
    val local: OpenHikesLocalDatabase,
    val storage: LibraryStorage,
    val recovery: LibraryRecovery? = null
) {
    companion object {
        const val PORTABLE_DB_NAME = "openhikes_portable.db"
        const val LOCAL_DB_NAME = "openhikes_local.db"

        /**
         * With less than this free the phone counts as full: opening and writing the two databases
         * takes a few hundred kilobytes for their logs, and what an app frees by closing its own is
         * soon taken by another.
         */
        private const val LEAST_USABLE_BYTES = 1024L * 1024L

        /**
         * The library's files: the portable database among the app's databases, the device-local one
         * in `noBackupFilesDir`. Nothing is opened until the first use of either.
         */
        fun onDisk(
            context: Context,
            policy: MigrationPolicy,
            ioDispatcher: CoroutineDispatcher,
            portableName: String = PORTABLE_DB_NAME,
            localPath: String = File(context.noBackupFilesDir, LOCAL_DB_NAME).absolutePath,
            usableBytes: () -> Long = { usableBytes(context.noBackupFilesDir) }
        ): OpenHikesDatabases {
            val files = LibraryRecoveryFiles(
                root = File(context.noBackupFilesDir, LibraryRecoveryFiles.DIRECTORY_NAME),
                portableFile = context.getDatabasePath(portableName),
                localFile = File(localPath),
                photoDirectory = File(context.noBackupFilesDir, LibraryStorage.PHOTO_DIRECTORY_NAME)
            )
            fun stage(opening: LibraryOpening) = buildOnDisk(
                context,
                MigrationPolicy.KEEP_UNMIGRATABLE,
                ioDispatcher,
                files.portable.path,
                files.local.path,
                usableBytes,
                opening
            )
            val opening = LibraryOpening(LibraryStartup(files, ::stage))
            val recovery = LibraryRecovery(files, opening) { stage(LibraryOpening()) }
            return buildOnDisk(context, policy, ioDispatcher, portableName, localPath, usableBytes, opening, recovery)
        }

        @Suppress("LongParameterList")
        private fun buildOnDisk(
            context: Context,
            policy: MigrationPolicy,
            ioDispatcher: CoroutineDispatcher,
            portableName: String,
            localPath: String,
            usableBytes: () -> Long,
            opening: LibraryOpening,
            recovery: LibraryRecovery? = null
        ): OpenHikesDatabases {
            File(localPath).parentFile?.mkdirs()
            val factory = KeepingOpenHelperFactory(opening)
            val portable = Room.databaseBuilder(context, OpenHikesDatabase::class.java, portableName)
                .addCallback(HikeRevisions)
                .openHelperFactory(factory)
                .migrating(OpenHikesMigrations.portable, policy)
                .build()
            val local = Room.databaseBuilder(context, OpenHikesLocalDatabase::class.java, localPath)
                .openHelperFactory(factory)
                .migrating(OpenHikesMigrations.local, policy)
                .build()
            return OpenHikesDatabases(
                portable = portable,
                local = local,
                storage = object : LibraryStorage {
                    override suspend fun open(): LibraryStorageState = withContext(ioDispatcher) { opening.open() }

                    override suspend fun canRecoverCorruption(): Boolean = withContext(ioDispatcher) {
                        recovery?.canRecover() == true
                    }

                    override suspend fun isPhoneFull(): Boolean = withContext(ioDispatcher) {
                        opening.open()
                        usableBytes() < LEAST_USABLE_BYTES
                    }
                },
                recovery = recovery
            )
        }

        /** A library that lives as long as the process, for UI-testing launches. */
        fun inMemory(context: Context): OpenHikesDatabases = OpenHikesDatabases(
            portable = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
                .addCallback(HikeRevisions)
                .build(),
            local = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java).build(),
            storage = LibraryStorage.Durable
        )

        private fun <T : RoomDatabase> RoomDatabase.Builder<T>.migrating(
            migrations: List<Migration>,
            policy: MigrationPolicy
        ): RoomDatabase.Builder<T> = apply {
            migrations.forEach { migration -> addMigrations(migration) }
            if (policy == MigrationPolicy.DROP_UNMIGRATABLE) fallbackToDestructiveMigration(dropAllTables = true)
        }
    }
}

/** What a database does with a version on disk it has no migration path from. */
enum class MigrationPolicy {
    /**
     * Drops every table and starts empty. Debug builds only, where schemas still move between
     * commits and a developer's test hikes are cheap.
     */
    DROP_UNMIGRATABLE,

    /**
     * Leaves the file exactly as it is and opens the library on temporary storage for the launch,
     * as a release build always does: a hiker's hikes are never dropped by an update.
     */
    KEEP_UNMIGRATABLE;

    companion object {
        /** The policy of the build this code was compiled into. */
        val forThisBuild: MigrationPolicy
            get() = if (BuildConfig.DEBUG) DROP_UNMIGRATABLE else KEEP_UNMIGRATABLE
    }
}

/** Not what Android could make by clearing caches: SQLite only writes, and is refused all the same. */
@SuppressLint("UsableSpace")
private fun usableBytes(directory: File): Long = directory.usableSpace
