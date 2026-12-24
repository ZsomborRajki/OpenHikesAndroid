package app.openhikes

import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.util.Log
import androidx.work.Configuration
import java.util.concurrent.Executor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/**
 * Keeps OpenHikes open on a phone with no storage left, where WorkManager's own database refuses to
 * open or to be written.
 *
 * WorkManager starts with the app and first puts its queue in order. It takes a refusal there for a
 * reason to end the process, unless it is given a handler, so the app closed at every launch until
 * there was room. After that start it writes on [executor] each time Android starts a job or a worker
 * ends, and a refusal there ends the process too, with a hike being recorded in it.
 *
 * A queue that could not be put in order is put in order when the app next starts. What was asked for
 * meanwhile is not queued, and WorkManager may have emptied its queue to open its database again. It
 * opens it anew for each request, so work is taken as soon as there is room, and whoever needs it asks
 * again: the widgets each time they are drawn, the watch for its map pictures, and the hiker for a
 * country, whose download then shows as failed.
 *
 * [executor] is given work that waits for the disk, and WorkManager's database reads on it too, so it
 * has several threads, and not the ones the app computes on, which are WorkManager's default and which
 * a large library keeps busy at launch.
 *
 * Only a refusal by the storage is set aside, and logged. Any other failure ends the app as before.
 */
internal fun Configuration.Builder.keepRunningOnFullStorage(
    executor: Executor = Dispatchers.IO.limitedParallelism(TASK_THREADS).asExecutor()
): Configuration.Builder = this
    .setInitializationExceptionHandler { error -> logOrThrow(error) }
    .setTaskExecutor { command ->
        executor.execute {
            try {
                command.run()
            } catch (error: SQLiteException) {
                logOrThrow(error)
            }
        }
    }

private fun logOrThrow(error: Throwable) {
    if (!error.isStorageRefusal) throw error
    Log.e(LOG_TAG, "WorkManager could not use its database; what it was asked for waits for room", error)
}

/**
 * Which of the three SQLite answers with no storage left depends on the file it could not grow: the
 * database, the shared memory beside its log, or one it had to make. WorkManager wraps the first
 * refusal of a start in an [IllegalStateException].
 */
private val Throwable.isStorageRefusal: Boolean
    get() = generateSequence(this) { it.cause }.any { cause ->
        cause is SQLiteFullException ||
            cause is SQLiteDiskIOException ||
            cause is SQLiteCantOpenDatabaseException ||
            cause.hidesARefusal
    }

/**
 * In the middle of a transaction SQLite answers a refusal by rolling back itself, as it otherwise does
 * only with no memory left or a query cut short. The platform then rolls back once more, and SQLite's
 * answer to that is thrown in place of the refusal, as a plain [SQLiteException] that only its words
 * tell apart from a mistake in the SQL.
 */
private val Throwable.hidesARefusal: Boolean
    get() = this is SQLiteException && message.orEmpty().startsWith("cannot rollback - no transaction is active")

/** The most that WorkManager gives its workers by default. */
private const val TASK_THREADS = 4
private const val LOG_TAG = "OpenHikesWork"
