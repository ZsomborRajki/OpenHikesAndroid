package app.openhikes.core.data

import android.system.ErrnoException
import android.system.OsConstants

/**
 * Whether this error came of a phone with no room: not a byte left on it, or none left of what it
 * gives OpenHikes. Android's file streams throw an [java.io.IOException] whose cause names the errno.
 */
fun Throwable.isOutOfStorage(): Boolean = generateSequence(this) { it.cause }
    .any { it is ErrnoException && (it.errno == OsConstants.ENOSPC || it.errno == OsConstants.EDQUOT) }
