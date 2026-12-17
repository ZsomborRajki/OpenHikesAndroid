package app.openhikes.wear.trail

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.watch.WatchTrailShelfCodec
import app.openhikes.core.model.WatchTrailShelf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Where the watch keeps the trails sent from the phone.
 */
interface WatchTrailStore {
    suspend fun read(): WatchTrailShelf

    suspend fun write(shelf: WatchTrailShelf)
}

/**
 * One file in `noBackupFilesDir`, which no backup or device transfer reads (and the app opts out
 * of both besides), replaced whole on every write so a crash leaves the old shelf or the new one.
 *
 * A shelf with no trails and nothing remembered deletes the file: once the hiker removes their
 * last trail, nothing of it is left on the watch. A removed trail is rewritten out of the file at
 * once; the file then holds only its id and the time of the copy removed, for a day.
 */
@Singleton
class FileWatchTrailStore internal constructor(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher
) : WatchTrailStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(File(context.noBackupFilesDir, DIRECTORY), ioDispatcher)

    private val file: File
        get() = File(directory, FILE_NAME)

    override suspend fun read(): WatchTrailShelf = withContext(ioDispatcher) {
        val bytes = try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (_: IOException) {
            null
        }
        bytes?.let(WatchTrailShelfCodec::decode) ?: WatchTrailShelf()
    }

    override suspend fun write(shelf: WatchTrailShelf) = withContext(ioDispatcher) {
        if (shelf.trails.isEmpty() && shelf.removed.isEmpty()) {
            file.delete()
            return@withContext
        }
        try {
            directory.mkdirs()
            val staging = File(directory, "$FILE_NAME.tmp")
            staging.writeBytes(WatchTrailShelfCodec.encode(shelf))
            if (!staging.renameTo(file)) staging.delete()
        } catch (_: IOException) {
            // The shelf stays in memory for this run; the phone can send the trail again.
        }
    }

    companion object {
        const val DIRECTORY = "trails"
        const val FILE_NAME = "sent-trails.json"
    }
}
