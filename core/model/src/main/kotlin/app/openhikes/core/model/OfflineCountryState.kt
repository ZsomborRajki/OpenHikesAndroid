package app.openhikes.core.model

import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/**
 * Installed offline country record persisted in the atomic device index (`index.json`).
 */
@Serializable
data class InstalledCountryRecord(
    val country: OfflineCountry,
    val installedAtEpochMillis: Long,
    @Required val hasDetail: Boolean = false,
    @Required val hasElevation: Boolean = false
) {
    val files: List<OfflineCountryFile>
        get() = country.files(withDetail = hasDetail, withElevation = hasElevation)

    val byteCount: Long
        get() = files.sumOf { it.byteCount }
}

/**
 * Download in progress persisted in `pending.json` so interrupted transfers recover cleanly across launches.
 *
 * [pausedConserving] remembers a download held back by Battery Saver or heat, so a relaunch during
 * WorkManager's backoff shows it paused, with its retry still scheduled, rather than failed.
 *
 * [failure] remembers a transfer that already ended in failure, so a relaunch shows that failure
 * and keeps its partial files, and a WorkManager request re-run after the process was reclaimed
 * transfers nothing until the hiker retries.
 *
 * [connectionRetry] remembers how many tries it has had after connection errors, and when the next
 * one is due, so a relaunch during that wait still says so. A list written before it existed has
 * none, and its downloads run as soon as they can.
 */
@Serializable
data class PendingCountryDownload(
    val country: OfflineCountry,
    val roles: List<OfflineFileRole>,
    val pausedConserving: Boolean = false,
    val failure: OfflineDownloadFailure? = null,
    val connectionRetry: OfflineConnectionRetry? = null
) {
    val files: List<OfflineCountryFile>
        get() = country.files.filter { it.role in roles }
}

/**
 * Lifecycle stage of an active or failed offline country download.
 */
enum class OfflineDownloadPhase {
    WAITING_FOR_WIFI,

    /**
     * A queued or streaming download held back by Battery Saver or severe thermal pressure. It keeps
     * its staged and partial bytes and its scheduled work, and resumes once the device stops
     * conserving, so it is not a failure the hiker has to retry.
     */
    PAUSED_CONSERVING,

    /**
     * Waiting to try again by itself after a connection error or a `5xx` answer, with its staged
     * and partial bytes kept and the try already scheduled (see [OfflineConnectionRetry]).
     */
    RETRYING,

    /**
     * The hiker tapped Try Again, and the server's list is being read before the download starts
     * again. Nothing runs for it yet, and only this process knows of the tap: `pending.json` goes on
     * saying what failed, so a launch after the process ended here shows that failure again.
     */
    STARTING,
    DOWNLOADING,
    CHECKING,
    FAILED
}

/**
 * Categorized failure reason shown on an offline country row and Hike Detail offline dialog.
 */
enum class OfflineDownloadFailure {
    CONNECTION,
    SPACE,
    DAMAGED,
    CONSERVING
}

/**
 * Live state of a single offline country download.
 */
data class OfflineCountryDownload(
    val country: OfflineCountry,
    val roles: List<OfflineFileRole>,
    val phase: OfflineDownloadPhase,
    val failure: OfflineDownloadFailure? = null,
    val writtenBytes: Long = 0L,
    val totalBytes: Long = country.files.filter { it.role in roles }.sumOf { it.byteCount },
    val stagedRoles: Set<OfflineFileRole> = emptySet(),
    val inFlightRoles: Set<OfflineFileRole> = emptySet(),
    val attemptId: Long = 0L,
    val connectionRetry: OfflineConnectionRetry? = null
) {
    val files: List<OfflineCountryFile>
        get() = country.files.filter { it.role in roles }

    val hasDetail: Boolean
        get() = files.any { it.role.isDetail }

    val hasElevation: Boolean
        get() = files.any { it.role.isElevation }

    val isStaged: Boolean
        get() = roles.isNotEmpty() && roles.all { it in stagedRoles }

    val progressFraction: Float
        get() = if (totalBytes <= 0L) {
            0f
        } else {
            (writtenBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }

    val remainingBytes: Long
        get() = (totalBytes - writtenBytes).coerceAtLeast(0L)

    /**
     * Whether its last try failed and no other has started, also while the hiker's Try Again is
     * still reading the server's list: no work may run for it, and `pending.json` keeps its [failure].
     */
    val isStopped: Boolean
        get() = phase == OfflineDownloadPhase.FAILED || phase == OfflineDownloadPhase.STARTING

    /**
     * Bytes this download still expects to write to disk, used when checking free storage before
     * starting or retrying a sibling country download.
     */
    val owedBytes: Long
        get() = if (isStopped) {
            files.filter { it.role in inFlightRoles }.sumOf { it.byteCount }
        } else {
            remainingBytes
        }

    /**
     * A same-build addition or repair owns the verified files plus the archives already held.
     * The catalog may have relisted or dropped one since installation, even while work was pending.
     * Keep unselected options in the catalog order without claiming an unrequested detail layer.
     */
    fun installedRecord(previous: InstalledCountryRecord?, installedAtEpochMillis: Long): InstalledCountryRecord {
        if (previous == null || previous.country.build != country.build) {
            return InstalledCountryRecord(country, installedAtEpochMillis, hasDetail, hasElevation)
        }
        val retained = previous.files
        val owned = (retained + files).associateBy { it.role }
        val detail = owned.keys.any { it.isDetail }
        val elevation = owned.keys.any { it.isElevation }
        val available = (country.files + retained).distinctBy { it.role }.mapNotNull { listed ->
            owned[listed.role] ?: listed.takeIf {
                (it.role.isDetail && !detail) || (it.role.isElevation && !elevation)
            }
        }
        return InstalledCountryRecord(country.copy(files = available), installedAtEpochMillis, detail, elevation)
    }
}

/**
 * Sort order options for the Offline Maps list.
 */
enum class OfflineCountrySort {
    NEAREST,
    NAME,
    LARGEST
}

/**
 * Catalog fetch lifecycle state for `countries/manifest.json`.
 */
enum class OfflineListPhase {
    IDLE,
    LOADING,
    LOADED,
    FAILED
}

/**
 * Readability status of the local atomic `index.json` / `pending.json` store.
 * When [UNREADABLE], nothing is swept or overwritten and new downloads are refused.
 */
enum class OfflineHoldingsState {
    READY,
    UNREADABLE
}

/**
 * Immutable snapshot of all offline country catalog, installed, and download state.
 */
data class OfflineCountriesState(
    val isAvailable: Boolean = true,
    val isPrepared: Boolean = false,
    val holdings: OfflineHoldingsState = OfflineHoldingsState.READY,
    val listPhase: OfflineListPhase = OfflineListPhase.IDLE,
    val catalogRevision: Long = 0L,
    val offered: List<OfflineCountry> = emptyList(),
    val installed: Map<String, InstalledCountryRecord> = emptyMap(),
    val downloads: Map<String, OfflineCountryDownload> = emptyMap(),
    val recovering: Set<String> = emptySet(),
    val unopenable: Map<String, Set<OfflineFileRole>> = emptyMap(),
    val includesDetail: Boolean = UserSettings.DEFAULT_OFFLINE_COUNTRIES_EXTRA_DETAIL,
    val includesElevation: Boolean = UserSettings.DEFAULT_OFFLINE_COUNTRIES_ELEVATION_DATA
) {
    /** Only offered or installed maps can contribute to a hike’s route coverage. */
    val coverageCountries: List<OfflineCountry>
        get() = offeredAndInstalled().values.toList()

    /**
     * Offline Maps also keeps a first download accessible for cancellation if the catalog is
     * missing or no longer offers the area. A returning offer always supplies the row again.
     */
    val listedCountries: List<OfflineCountry>
        get() {
            val byId = offeredAndInstalled()
            for ((id, download) in downloads) {
                byId.putIfAbsent(id, download.country)
            }
            return byId.values.toList()
        }

    private fun offeredAndInstalled(): LinkedHashMap<String, OfflineCountry> {
        val byId = LinkedHashMap<String, OfflineCountry>(offered.size + installed.size)
        for (country in offered) {
            byId[country.id] = country
        }
        for ((id, record) in installed) {
            byId.putIfAbsent(id, record.country)
        }
        return byId
    }

    val installedByteCount: Long
        get() = installed.values.sumOf { it.byteCount }

    fun isDrawn(countryId: String): Boolean {
        if (countryId !in installed) return false
        return OfflineFileRole.BASEMAP !in unopenable[countryId].orEmpty()
    }

    fun needsRepair(countryId: String): Boolean = countryId in installed && unopenable[countryId].orEmpty().isNotEmpty()

    /**
     * Whether no download is running, failed, or being finished from its staged files for [countryId].
     */
    fun isSettled(countryId: String): Boolean = countryId !in downloads && countryId !in recovering

    /**
     * Whether the current *Extra Detail* and *Elevation Data* switches ask for [role]; mandatory
     * roles are always wanted.
     */
    fun wants(role: OfflineFileRole): Boolean =
        (includesDetail || !role.isDetail) && (includesElevation || !role.isElevation)

    fun hasUpdate(country: OfflineCountry): Boolean {
        val current = installed[country.id] ?: return false
        return country.build > current.country.build
    }

    /**
     * Returns the catalog entry for [record] when the server still offers that exact build, or
     * `null` if the server moved to a newer build or removed the area.
     */
    fun offeredBuild(record: InstalledCountryRecord): OfflineCountry? =
        offered.firstOrNull { it.id == record.country.id && it.build == record.country.build }

    /**
     * Files a fresh download or update of [country] brings under the current switches, or — for an
     * area already installed at that exact build — only files that failed to open plus any newly
     * listed mandatory files. Switch-controlled extras for already-installed areas come solely via
     * [addition].
     */
    fun filesToFetch(country: OfflineCountry): List<OfflineCountryFile> {
        val current = installed[country.id]
        if (current == null || current.country.build != country.build) {
            return country.files(withDetail = includesDetail, withElevation = includesElevation)
        }
        val broken = unopenable[country.id].orEmpty()
        val repairFiles = current.files.filter { it.role in broken }
        val gained = gainedFiles(listed = country, record = current)
        return (repairFiles + gained).distinctBy { it.fileName }
    }

    /**
     * Files to fetch when retrying [failed] at its same build: a fresh download/update follows the
     * current switches; an addition or repair for an installed build asks only for what [failed]
     * requested that is still wanted (or still unopenable if already held).
     */
    fun filesToRetry(failed: OfflineCountryDownload): List<OfflineCountryFile> {
        val current = installed[failed.country.id]
        if (current == null || current.country.build != failed.country.build) {
            return filesToFetch(failed.country)
        }
        val broken = unopenable[failed.country.id].orEmpty()
        val heldNames = current.files.map { it.fileName }.toSet()
        return failed.files.filter { file ->
            if (file.fileName in heldNames) file.role in broken else wants(file.role)
        }
    }

    /**
     * Optional files the switches ask for that installed [countryId] currently lacks, together with
     * any mandatory files gained by its same build since installation.
     */
    fun addition(countryId: String): OfflineCountryOffer? {
        val record = installed[countryId]
        val listed = if (record != null && isSettled(countryId) && !needsRepair(countryId)) {
            offeredBuild(record)
        } else {
            null
        }
        val asked = if (record != null && listed != null) {
            val heldNames = record.files.map { it.fileName }.toSet()
            listed.files.filter { it.role.isOptional && wants(it.role) && it.fileName !in heldNames }
        } else {
            emptyList()
        }
        return if (record != null && listed != null && asked.isNotEmpty()) {
            val files = gainedFiles(listed = listed, record = record) + asked
            OfflineCountryOffer(extras = OfflineCountryExtra.fromFiles(asked), files = files)
        } else {
            null
        }
    }

    /**
     * Optional files installed [countryId] currently holds that the switches no longer ask for.
     * Offered regardless of server availability because deleting requires no network.
     */
    fun removal(countryId: String): OfflineCountryOffer? {
        val record = installed[countryId]
        val unasked = if (record != null && isSettled(countryId)) {
            record.files.filter { !wants(it.role) }
        } else {
            emptyList()
        }
        return if (unasked.isNotEmpty()) {
            OfflineCountryOffer(extras = OfflineCountryExtra.fromFiles(unasked), files = unasked)
        } else {
            null
        }
    }

    fun byteCount(country: OfflineCountry): Long = filesToFetch(country).sumOf { it.byteCount }

    fun listedByteCount(country: OfflineCountry): Long {
        val current = installed[country.id]
        return if (current != null && !hasUpdate(country)) {
            current.byteCount
        } else {
            country.byteCount(withDetail = includesDetail, withElevation = includesElevation)
        }
    }

    companion object {
        /**
         * Mandatory (non-optional) files that [listed] now advertises for the same build as
         * [record] which [record] does not yet hold.
         */
        fun gainedFiles(listed: OfflineCountry, record: InstalledCountryRecord): List<OfflineCountryFile> {
            val heldNames = record.files.map { it.fileName }.toSet()
            return listed.files.filter { !it.role.isOptional && it.fileName !in heldNames }
        }
    }
}
