package app.openhikes.core.common.backup

import app.openhikes.core.model.InterruptedBackupFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A library backup or restore as it is written down while it runs, so that a later launch can tell it
 * never finished: the [backup] it is, or a restore. It names a document on this device, so it is
 * device-bound and never part of a backup.
 */
@Serializable
data class LibraryTransferRecord(val backup: Backup? = null) {
    /**
     * A backup to the document at [uri], called [name], which [replacesFile] when it already held
     * something. [opened] is whether the backup had emptied it, and [fate] what the launch that
     * found this record did about it, kept until the hiker has been told.
     */
    @Serializable
    data class Backup(
        val uri: String,
        val name: String,
        val replacesFile: Boolean,
        val startedAtEpochMillis: Long,
        val opened: Boolean = false,
        val fate: InterruptedBackupFile.Fate? = null
    )

    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        /** The record in [text], or `null` when it is not one. */
        fun decodeOrNull(text: String): LibraryTransferRecord? = try {
            Json.decodeFromString(serializer(), text)
        } catch (_: IllegalArgumentException) {
            // A SerializationException is one too.
            null
        }
    }
}
