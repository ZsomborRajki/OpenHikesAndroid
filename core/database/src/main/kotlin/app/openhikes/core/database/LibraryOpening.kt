package app.openhikes.core.database

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.openhikes.core.common.storage.LibraryStorageState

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
internal class LibraryOpening {
    private val members = ArrayList<KeepingOpenHelper>(2)

    @Volatile
    private var state: LibraryStorageState? = null

    /** Adds a database to open together with the others. Every one is added before any opens. */
    @Synchronized
    fun register(member: KeepingOpenHelper) {
        check(state == null) { "Every library database is built before any of them opens" }
        members += member
    }

    /** Opens every database if none has been yet, blocking on disk, and answers where they are. */
    fun open(): LibraryStorageState = state ?: synchronized(this) {
        state ?: decide().also { state = it }
    }

    private fun decide(): LibraryStorageState {
        val opensOnDisk = members.all { it.openOnDisk() }
        members.forEach { member -> if (opensOnDisk) member.settleOnDisk() else member.settleTemporary() }
        return if (opensOnDisk) LibraryStorageState.DURABLE else LibraryStorageState.TEMPORARY
    }
}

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
        return KeepingOpenHelper(onDisk, keeping, temporary, opening).also(opening::register)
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
    private val opening: LibraryOpening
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
     * Opens the file, migrating it if Room can; false, with the file closed as it is, if not. A file
     * SQLite reported corrupt on the way is not open, even when a second attempt got past it.
     */
    @Suppress("TooGenericExceptionCaught") // Whatever stops the file opening, the answer is the same.
    fun openOnDisk(): Boolean {
        val opened = try {
            onDisk.writableDatabase
            true
        } catch (_: RuntimeException) {
            false
        }
        val keptOpen = opened && !callback.reportedCorruption
        if (!keptOpen) onDisk.close()
        return keptOpen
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
