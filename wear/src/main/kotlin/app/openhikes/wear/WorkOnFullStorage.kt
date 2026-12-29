package app.openhikes.wear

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
 * Keeps OpenHikes running when a full watch cannot open or write to WorkManager's database.
 * Each app configures WorkManager separately. Keep the handling of storage failures at startup
 * and during tasks in sync with the phone's `WorkOnFullStorage.kt` in `:app`.
 *
 * The one job here is the background retry of a hike the phone has not stored, which every round of
 * sending arms again ([app.openhikes.wear.record.WorkManagerWatchWalkRetryScheduler]), and the hike
 * itself stays on the watch meanwhile.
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
