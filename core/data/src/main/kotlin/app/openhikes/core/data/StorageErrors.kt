package app.openhikes.core.data

import android.database.SQLException
import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Whether this error came of a phone with no room: not a byte left on it, or none left of what it
 * gives OpenHikes. Android's file streams throw an [IOException] whose cause names the errno.
 */
fun Throwable.isOutOfStorage(): Boolean = generateSequence(this) { it.cause }
    .any { it is ErrnoException && (it.errno == OsConstants.ENOSPC || it.errno == OsConstants.EDQUOT) }

/** What [block] answers, or the failure of the photo files or the database that stopped it. A cancellation goes on. */
internal suspend fun <T> runPhotoCatching(block: suspend () -> Result<T>): Result<T> = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: SQLException) {
    Result.failure(error)
} catch (error: IOException) {
    Result.failure(error)
} catch (error: IllegalStateException) {
    Result.failure(error)
}
