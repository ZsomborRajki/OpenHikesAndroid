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
 * What was asked for meanwhile is not queued, and WorkManager may have emptied its queue to open its
 * database again. It opens it anew for each request, so work is taken as soon as there is room, and
 * whoever needs it asks again: the country downloads
 * ([app.openhikes.core.data.OfflineCountryRepository.start]), the widgets each time they are drawn,
 * and the watch for its map pictures.
 *
 * Only a refusal by the storage is set aside, and logged. Any other failure ends the app as before.
 */
internal fun Configuration.Builder.keepRunningOnFullStorage(
    executor: Executor = Dispatchers.Default.asExecutor()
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
        cause is SQLiteFullException || cause is SQLiteDiskIOException || cause is SQLiteCantOpenDatabaseException
    }

private const val LOG_TAG = "OpenHikesWork"
