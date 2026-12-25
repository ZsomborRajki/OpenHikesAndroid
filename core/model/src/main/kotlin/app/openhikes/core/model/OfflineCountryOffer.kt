package app.openhikes.core.model

/**
 * Optional parts of an offline country bundle controlled by switches in Offline Maps:
 * zoom-15 vector tiles (*Extra Detail*) and Copernicus DEM squares (*Elevation Data*).
 */
enum class OfflineCountryExtra {
    DETAIL,
    ELEVATION;

    companion object {
        /**
         * Returns the switch-controlled extra corresponding to [role], or `null` for files every
         * download takes automatically.
         */
        fun fromRoleOrNull(role: OfflineFileRole): OfflineCountryExtra? = when {
            role.isDetail -> DETAIL
            role.isElevation -> ELEVATION
            else -> null
        }

        /**
         * Collects the distinct optional extras represented by [files].
         */
        fun fromFiles(files: List<OfflineCountryFile>): Set<OfflineCountryExtra> =
            files.mapNotNull { fromRoleOrNull(it.role) }.toSet()
    }
}

/**
 * Actionable offer shown on a downloaded country's row when *Extra Detail* or *Elevation Data*
 * differs from what is stored on disk: either files to add or files to delete.
 */
data class OfflineCountryOffer(val extras: Set<OfflineCountryExtra>, val files: List<OfflineCountryFile>) {
    /**
     * Bytes this offer will download when adding, or free on disk when removing.
     */
    val byteCount: Long
        get() = files.sumOf { it.byteCount }
}
