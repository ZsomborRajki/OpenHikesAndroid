package app.openhikes.core.location

import app.openhikes.core.model.TrackJournalMetadata
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Whether the hiker saw a recording standing still on the recording screen, kept beside its journal so
 * that a later process does not tell them of it again. It stands for the recording as it was then:
 * once anything more is written to that, it is no longer the one they saw. Best effort: a mark that
 * cannot be written or read costs one more notification.
 */
internal class SeenRecordingMark(directory: File, private val ioDispatcher: CoroutineDispatcher) {
    private val file = File(directory, FILE_NAME)

    suspend fun put(session: TrackJournalMetadata) {
        withContext(ioDispatcher) { runCatching { file.writeText(session.mark) } }
    }

    suspend fun isOn(session: TrackJournalMetadata): Boolean = withContext(ioDispatcher) {
        runCatching { file.readText() }.getOrNull() == session.mark
    }

    fun clear() {
        file.delete()
    }

    private val TrackJournalMetadata.mark: String
        get() = "$sessionId $lastUpdatedAtEpochMillis"

    private companion object {
        const val FILE_NAME = "recording.seen"
    }
}
