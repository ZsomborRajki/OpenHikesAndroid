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
     * A backup to the document at [uri]. [createdAtEpochMillis] is the time in the manifest it begins
     * with, which tells what this backup wrote from what any other did. [name] is what the document is
     * called and [replacesFile] whether it held something before, both `null` until its provider has
     * answered. [fate] is what the launch that found this record did about it, kept until the hiker
     * has been told.
     */
    @Serializable
    data class Backup(
        val uri: String,
        val createdAtEpochMillis: Long,
        val name: String? = null,
        val replacesFile: Boolean? = null,
        val stage: Stage = Stage.PICKED,
        val fate: InterruptedBackupFile.Fate? = null
    )

    /** How far a backup got, written down before it goes on. */
    @Serializable
    enum class Stage {
        /** The document has not been opened, and holds what it held before. */
        PICKED,

        /** Nothing has been written to the document, though opening it may have emptied it. */
        OPENING,

        /** The document holds part of the backup at most: its end has not been written. */
        WRITING,

        /** The end is being written, so the document may hold the whole backup. */
        FINISHING
    }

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
