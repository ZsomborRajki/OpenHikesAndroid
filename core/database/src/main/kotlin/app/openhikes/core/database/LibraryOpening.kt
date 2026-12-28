package app.openhikes.core.database

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.openhikes.core.common.storage.LibraryStorageState
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Opens the portable and the device-local database together: both on disk, or neither.
 *
 * The first use of either database, from whichever thread asks first, opens both files, running
 * any migrations as Room would. Only when both open does either stay on disk. When one cannot be
 * opened (a version this build has no migration for, a newer version an older build meets, a
 * schema whose identity does not match its version, a file SQLite reports corrupt, a disk that
 * refuses), both are closed as they are and the library runs on empty in-memory databases until
 * the process ends. The files are not touched again; a later build that can read them, or a hiker
 * who copies them off the phone, finds them as they were.
 *
 * Together, because the device-local rows only make sense beside the portable hikes they describe.
 * A device-local store on disk beside an empty stand-in would read every hike as deleted, and settle
 * a walk under way, a recording draft's owner, or a Health Connect filing against hikes that are
 * only out of reach this launch.
 */
internal class LibraryOpening(private val liveFiles: LibraryRecoveryFiles? = null) {
    private val members = ArrayList<KeepingOpenHelper>(2)

    @Volatile
    private var result: LibraryOpenResult? = null

    /** Adds a database to open together with the others. Every one is added before any opens. */
    @Synchronized
    fun register(member: KeepingOpenHelper) {
        check(result == null) { "Every library database is built before any of them opens" }
        members += member
    }

    /** Opens every database if none has been yet, blocking on disk, and answers where they are. */
    fun open(): LibraryStorageState = outcome().storage

    fun outcome(): LibraryOpenResult = result ?: synchronized(this) {
        result ?: decide().also { result = it }
    }

    private fun decide(): LibraryOpenResult {
        val outcomes = try {
            liveFiles?.rollBackInterrupted()
            openMembers()
        } catch (_: IOException) {
            // Rollback or inspection failed. Opening any part could change it.
            emptyList()
        }
        val opensOnDisk = outcomes.isNotEmpty() && outcomes.all { it == LibraryFileOpenResult.OPEN }
        members.forEach { member -> if (opensOnDisk) member.settleOnDisk() else member.settleTemporary() }
        return LibraryOpenResult(
            storage = if (opensOnDisk) LibraryStorageState.DURABLE else LibraryStorageState.TEMPORARY,
            canRecoverCorruption = LibraryFileOpenResult.CORRUPT in outcomes &&
                LibraryFileOpenResult.UNAVAILABLE !in outcomes,
            portableOpened = outcomes.getOrNull(0) == LibraryFileOpenResult.OPEN,
            localOpened = outcomes.getOrNull(1) == LibraryFileOpenResult.OPEN
        )
    }

    private fun openMembers(): List<LibraryFileOpenResult> {
        val outcomes = ArrayList<LibraryFileOpenResult>(members.size)
        // Check existing members before creating a missing peer. A damaged or incompatible file
        // can make this whole launch temporary regardless of which database used to be present.
        for (member in members) {
            val outcome = member.openOnDisk(onlyIfPresent = true)
            outcomes += outcome
            if (outcome == LibraryFileOpenResult.UNAVAILABLE) break
        }
        if (outcomes.firstOrNull() == LibraryFileOpenResult.ABSENT && portableWasLost(outcomes)) {
            outcomes[0] = LibraryFileOpenResult.CORRUPT
        }
        if (LibraryFileOpenResult.CORRUPT in outcomes || LibraryFileOpenResult.UNAVAILABLE in outcomes) return outcomes
        for (index in outcomes.indices) {
            if (outcomes[index] == LibraryFileOpenResult.ABSENT) {
                val outcome = members[index].openOnDisk(onlyIfPresent = false)
                outcomes[index] = outcome
                if (outcome != LibraryFileOpenResult.OPEN) break
            }
        }
        return outcomes
    }

    /**
     * First creation always starts with the portable file. An interruption can leave it empty,
     * but never beside an initialized local database. A recovery stage, on the other hand,
     * deliberately starts with just the healthy member, so only check the live pair.
     */
    private fun portableWasLost(outcomes: List<LibraryFileOpenResult>): Boolean =
        liveFiles != null && (outcomes.getOrNull(1) == LibraryFileOpenResult.OPEN || liveFiles.hasLogsOrPhotos())
}

internal data class LibraryOpenResult(
    val storage: LibraryStorageState,
    val canRecoverCorruption: Boolean,
    val portableOpened: Boolean,
    val localOpened: Boolean
)

internal enum class LibraryFileOpenResult { OPEN, ABSENT, CORRUPT, UNAVAILABLE }

/**
 * Builds every Room open helper of one [LibraryOpening]: the database file, which nothing in the
 * open helper may delete, and an in-memory stand-in made only if the file cannot be opened.
 *
 * Two paths in the framework helper delete a database file, and both are closed here. Its
 * retry-then-delete recovery from an error while opening is off (`allowDataLossOnRecovery(false)`).
 * SQLite's report of a corrupt file (a damaged header, a page that does not parse) reaches
 * [SupportSQLiteOpenHelper.Callback.onCorruption] instead, whose default deletes the file and every
 * file attached to it whatever that setting says; [KeepingCallback] takes its place.
 */
internal class KeepingOpenHelperFactory(
    private val opening: LibraryOpening,
    private val framework: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory()
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val keeping = KeepingCallback(configuration.callback)
        val onDisk = framework.create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(keeping)
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(false)
                .build()
        )
        val temporary = {
            framework.create(
                SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                    .name(null)
                    .callback(configuration.callback)
                    .build()
            )
        }
        val file = configuration.name?.let { name ->
            if (configuration.useNoBackupDirectory) {
                File(configuration.context.noBackupFilesDir, name)
            } else {
                configuration.context.getDatabasePath(name)
            }
        }
        return KeepingOpenHelper(onDisk, keeping, temporary, opening) {
            // SQLite silently initializes a zero-byte file. Defer that just like creation.
            file != null && (Files.notExists(file.toPath()) || Files.size(file.toPath()) == 0L)
        }.also(opening::register)
    }
}

/**
 * Room's callback for a file on disk, except that SQLite's report of a corrupt file keeps the file.
 *
 * The default [SupportSQLiteOpenHelper.Callback.onCorruption] closes the database and deletes it
 * with every file attached to it, and the framework then opens a new, empty one in its place: the
 * hiker's whole library, gone without a word, on a launch that reads as durable. Here the database
 * is closed and the report kept. During the open, [KeepingOpenHelper.openOnDisk] then never counts
 * the file as open, and the launch turns temporary. Later in a launch that opened the file on disk,
 * [KeepingOpenHelper] refuses to open it again, so the rest of the launch fails at the library like
 * any other database error rather than writing on into a damaged file. The file stays exactly as
 * SQLite found it.
 */
internal class KeepingCallback(private val room: SupportSQLiteOpenHelper.Callback) :
    SupportSQLiteOpenHelper.Callback(room.version) {
    @Volatile
    var reportedCorruption: Boolean = false
        private set

    override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

    override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
        room.onUpgrade(db, oldVersion, newVersion)

    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
        room.onDowngrade(db, oldVersion, newVersion)

    override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

    @Suppress("TooGenericExceptionCaught") // Closing a damaged file may fail any way; it is kept either way.
    override fun onCorruption(db: SupportSQLiteDatabase) {
        reportedCorruption = true
        try {
            if (db.isOpen) db.close()
        } catch (_: RuntimeException) {
            // Already unusable: what matters is that the file is not deleted.
        }
    }
}

/**
 * One database's open helper: the file on disk once [LibraryOpening] has opened every database
 * there, and otherwise an in-memory stand-in Room creates from scratch.
 */
internal class KeepingOpenHelper(
    private val onDisk: SupportSQLiteOpenHelper,
    private val callback: KeepingCallback,
    private val makeTemporary: () -> SupportSQLiteOpenHelper,
    private val opening: LibraryOpening,
    private val fileIsAbsent: () -> Boolean = { false }
) : SupportSQLiteOpenHelper {
    @Volatile
    private var settled: SupportSQLiteOpenHelper? = null

    override val databaseName: String?
        get() = onDisk.databaseName

    override val writableDatabase: SupportSQLiteDatabase
        get() = usable().writableDatabase

    override val readableDatabase: SupportSQLiteDatabase
        get() = usable().readableDatabase

    /** Room asks before anything opens; an in-memory stand-in has no log to write ahead to. */
    override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
        onDisk.setWriteAheadLoggingEnabled(enabled)
    }

    override fun close() {
        (settled ?: onDisk).close()
    }

    /**
     * Opens the file, migrating it if Room can. A report of corruption rules out an open even
     * when the helper managed a retry. Other failures never authorize backup recovery.
     */
    @Suppress("TooGenericExceptionCaught") // Room and SQLite use several runtime exceptions when opening.
    fun openOnDisk(onlyIfPresent: Boolean): LibraryFileOpenResult {
        // An absent peer gives us nothing to diagnose. Leave its path empty until we know both
        // members can stay on disk or a verified recovery is ready to install.
        if (onlyIfPresent && fileIsAbsent()) return LibraryFileOpenResult.ABSENT
        val outcome = try {
            onDisk.writableDatabase
            LibraryFileOpenResult.OPEN
        } catch (_: SQLiteDatabaseCorruptException) {
            LibraryFileOpenResult.CORRUPT
        } catch (_: RuntimeException) {
            LibraryFileOpenResult.UNAVAILABLE
        }
        val result = if (callback.reportedCorruption) LibraryFileOpenResult.CORRUPT else outcome
        if (result != LibraryFileOpenResult.OPEN) onDisk.close()
        return result
    }

    fun settleOnDisk() {
        settled = onDisk
    }

    fun settleTemporary() {
        onDisk.close()
        settled = makeTemporary()
    }

    /**
     * The settled helper, except a file SQLite reported corrupt after it opened: the framework helper
     * would open it again at the next use, and the launch would go on writing into a damaged file.
     */
    private fun usable(): SupportSQLiteOpenHelper = settled().also { helper ->
        if (helper === onDisk && callback.reportedCorruption) {
            throw SQLiteDatabaseCorruptException("The library file was reported corrupt and is kept closed")
        }
    }

    private fun settled(): SupportSQLiteOpenHelper = settled ?: run {
        opening.open()
        checkNotNull(settled)
    }
}
