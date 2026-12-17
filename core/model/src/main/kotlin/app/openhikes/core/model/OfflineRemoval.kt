package app.openhikes.core.model

/** What the hiker asked to take off the device from the Offline Maps screen. */
enum class OfflineRemovalKind {
    /** *Cancel Download*: stops a download and deletes what it brought so far. */
    CANCEL_DOWNLOAD,

    /** *Delete*: removes a downloaded area, and first any download under way for it. */
    DELETE_COUNTRY,

    /** *Remove Extra Detail* / *Remove Elevation Data*: deletes extras the switches no longer ask for. */
    REMOVE_EXTRAS
}

/** A build of an area and some of its files: what a removal was asked about. */
data class OfflineFileSet(val build: String, val roles: Set<OfflineFileRole>)

/**
 * One removal the hiker asked for, pinned to what it was asked about, so that trying it again
 * after it failed removes the same files or nothing ([OfflineCountriesState.retryOf]).
 *
 * [installed] is what it deletes of the downloaded area: every file it holds for
 * [OfflineRemovalKind.DELETE_COUNTRY], the extras offered for removal for
 * [OfflineRemovalKind.REMOVE_EXTRAS], and `null` for [OfflineRemovalKind.CANCEL_DOWNLOAD].
 * [download] is the download it stops: the one canceled, or the one a delete stops first; `null`
 * when none was under way, or once a refused delete had already stopped it.
 */
data class OfflineRemoval(
    val kind: OfflineRemovalKind,
    val countryId: String,
    val installed: OfflineFileSet? = null,
    val download: OfflineFileSet? = null
) {
    /** The extras [OfflineRemovalKind.REMOVE_EXTRAS] deletes; empty for the other kinds. */
    val extras: Set<OfflineCountryExtra>
        get() = if (kind == OfflineRemovalKind.REMOVE_EXTRAS) {
            installed?.roles.orEmpty().mapNotNull { OfflineCountryExtra.fromRoleOrNull(it) }.toSet()
        } else {
            emptySet()
        }
}

/**
 * The removal a tap on [kind] for [countryId] asks for now, or `null` when there is nothing it
 * would remove: no download to cancel, no area to delete, or no extras offered for removal.
 */
fun OfflineCountriesState.removalOf(kind: OfflineRemovalKind, countryId: String): OfflineRemoval? {
    val download = downloads[countryId]?.fileSet()
    return when (kind) {
        OfflineRemovalKind.CANCEL_DOWNLOAD -> download?.let { OfflineRemoval(kind, countryId, download = it) }

        OfflineRemovalKind.DELETE_COUNTRY -> installed[countryId]?.let { record ->
            OfflineRemoval(kind, countryId, installed = record.fileSet(), download = download)
        }

        OfflineRemovalKind.REMOVE_EXTRAS -> {
            val record = installed[countryId]
            val offer = removal(countryId)
            if (record != null && offer != null) {
                OfflineRemoval(
                    kind = kind,
                    countryId = countryId,
                    installed = OfflineFileSet(record.country.build, offer.files.map { it.role }.toSet())
                )
            } else {
                null
            }
        }
    }
}

/**
 * What trying [failed] again removes now, or `null` when the files it was about are no longer
 * there as they were, and a retry must touch nothing:
 *
 * - a cancel stops only a download of the same build bringing the same files;
 * - a delete removes the area only while the same build with the same files is downloaded, and
 *   stops a download only if it is the one it would have stopped then;
 * - removing extras deletes only those it was asked about that are still offered for removal.
 *
 * So a download started, an update installed or a switch turned back on since the failure is never
 * undone by an old Try Again.
 */
fun OfflineCountriesState.retryOf(failed: OfflineRemoval): OfflineRemoval? {
    val now = removalOf(failed.kind, failed.countryId)
    return when (failed.kind) {
        OfflineRemovalKind.CANCEL_DOWNLOAD -> now?.takeIf { it.download == failed.download }

        OfflineRemovalKind.DELETE_COUNTRY -> now?.takeIf {
            it.installed == failed.installed && (it.download == null || it.download == failed.download)
        }

        OfflineRemovalKind.REMOVE_EXTRAS -> {
            val asked = failed.installed
            val offered = now?.installed
            val roles = if (asked != null && offered != null && offered.build == asked.build) {
                asked.roles intersect offered.roles
            } else {
                emptySet()
            }
            if (offered != null && roles.isNotEmpty()) now.copy(installed = offered.copy(roles = roles)) else null
        }
    }
}

private fun OfflineCountryDownload.fileSet(): OfflineFileSet = OfflineFileSet(country.build, roles.toSet())

private fun InstalledCountryRecord.fileSet(): OfflineFileSet =
    OfflineFileSet(country.build, files.map { it.role }.toSet())
