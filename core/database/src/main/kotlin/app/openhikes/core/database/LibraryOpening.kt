package app.openhikes.core.database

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
 * schema whose identity does not match its version, a disk that refuses), both are closed as they
 * are and the library runs on empty in-memory databases until the process ends. The files are not
 * touched again; a later build that can read them opens them as they were.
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
 * Builds every Room open helper of one [LibraryOpening]: the database file, which the framework
 * helper may never delete to recover from an error, and an in-memory stand-in made only if the file
 * cannot be opened.
 */
internal class KeepingOpenHelperFactory(
    private val opening: LibraryOpening,
    private val framework: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory()
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val onDisk = framework.create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(configuration.callback)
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
        return KeepingOpenHelper(onDisk, temporary, opening).also(opening::register)
    }
}

/**
 * One database's open helper: the file on disk once [LibraryOpening] has opened every database
 * there, and otherwise an in-memory stand-in Room creates from scratch.
 */
internal class KeepingOpenHelper(
    private val onDisk: SupportSQLiteOpenHelper,
    private val makeTemporary: () -> SupportSQLiteOpenHelper,
    private val opening: LibraryOpening
) : SupportSQLiteOpenHelper {
    @Volatile
    private var settled: SupportSQLiteOpenHelper? = null

    override val databaseName: String?
        get() = onDisk.databaseName

    override val writableDatabase: SupportSQLiteDatabase
        get() = settled().writableDatabase

    override val readableDatabase: SupportSQLiteDatabase
        get() = settled().readableDatabase

    /** Room asks before anything opens; an in-memory stand-in has no log to write ahead to. */
    override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
        onDisk.setWriteAheadLoggingEnabled(enabled)
    }

    override fun close() {
        (settled ?: onDisk).close()
    }

    /** Opens the file, migrating it if Room can; false, with the file closed as it is, if not. */
    @Suppress("TooGenericExceptionCaught") // Whatever stops the file opening, the answer is the same.
    fun openOnDisk(): Boolean = try {
        onDisk.writableDatabase
        true
    } catch (_: RuntimeException) {
        onDisk.close()
        false
    }

    fun settleOnDisk() {
        settled = onDisk
    }

    fun settleTemporary() {
        onDisk.close()
        settled = makeTemporary()
    }

    private fun settled(): SupportSQLiteOpenHelper = settled ?: run {
        opening.open()
        checkNotNull(settled)
    }
}
