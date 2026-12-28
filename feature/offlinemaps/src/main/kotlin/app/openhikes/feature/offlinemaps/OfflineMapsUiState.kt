package app.openhikes.feature.offlinemaps

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryEntry
import app.openhikes.core.model.OfflineCountryExtra
import app.openhikes.core.model.OfflineCountryOffer
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.model.OfflineDirectorySection
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineListPhase
import app.openhikes.core.model.OfflineRemovalKind
import kotlinx.coroutines.flow.StateFlow

/** A choice on the Offline Maps screen that is saved before it takes effect. */
enum class OfflineMapsOption {
    EXTRA_DETAIL,
    ELEVATION_DATA,

    /** *Use the OpenHikes Map*, which switches the active map style. */
    OPENHIKES_MAP
}

/**
 * A cancel or removal that could not be done, as the failure notice tells it: [countryName] is the
 * area, [extras] what [OfflineRemovalKind.REMOVE_EXTRAS] was to remove, and [downloadGoesOn]
 * whether the download a cancel failed to stop is still under way (not failed).
 */
@Immutable
data class OfflineRemovalNotice(
    val kind: OfflineRemovalKind,
    val countryName: String,
    val extras: Set<OfflineCountryExtra> = emptySet(),
    val downloadGoesOn: Boolean = false
)

/**
 * UI state rendered by [OfflineMapsScreen]. Progress flows are read only in their own rows.
 */
@Stable
data class OfflineMapsUiState(
    val isAvailable: Boolean = true,
    val isPrepared: Boolean = false,
    val holdings: OfflineHoldingsState = OfflineHoldingsState.READY,
    val listPhase: OfflineListPhase = OfflineListPhase.IDLE,
    val isRetryingHoldingsRead: Boolean = false,
    val isRetryingCatalogRefresh: Boolean = false,
    val sort: OfflineCountrySort = OfflineCountrySort.NAME,
    val availableSorts: List<OfflineCountrySort> = listOf(OfflineCountrySort.NAME, OfflineCountrySort.LARGEST),
    val searchQuery: String = "",
    /**
     * What the *Extra Detail* switch shows: the value asked for while a change is being written,
     * the stored value otherwise. The sizes and offers follow the stored value only.
     */
    val includesDetail: Boolean = true,
    /** What the *Elevation Data* switch shows, the way [includesDetail] does. */
    val includesElevation: Boolean = true,
    val showUseOpenHikesBanner: Boolean = false,
    val activeMapStyleId: String = "",
    val selectedCountryId: String? = null,
    val expandedGroups: Set<String> = emptySet(),
    val unfinished: List<OfflineCountryEntry> = emptyList(),
    val downloaded: List<OfflineCountryEntry> = emptyList(),
    val sections: List<OfflineDirectorySection> = emptyList(),
    val searchResults: List<OfflineCountryEntry> = emptyList(),
    val installed: Map<String, InstalledCountryRecord> = emptyMap(),
    val downloads: Map<String, OfflineCountryDownload> = emptyMap(),
    val additions: Map<String, OfflineCountryOffer> = emptyMap(),
    val removals: Map<String, OfflineCountryOffer> = emptyMap(),
    val unopenable: Map<String, Set<OfflineFileRole>> = emptyMap(),
    val installedByteCount: Long = 0L,
    val scrollRevealCountryId: String? = null,
    val scrollRevealTick: Long = 0L,
    /** The options whose latest change did not save; they show the stored value again. */
    val failedOptions: Set<OfflineMapsOption> = emptySet(),
    /**
     * Cancels and removals whose latest try could not change the list on disk; what they were
     * about is still there. Oldest first.
     */
    val failedRemovals: List<OfflineRemovalNotice> = emptyList(),
    val downloadWrittenBytes: Map<String, StateFlow<Long>> = emptyMap()
) {
    val isRetrying: Boolean
        get() = isRetryingHoldingsRead || isRetryingCatalogRefresh

    val isSearching: Boolean
        get() = searchQuery.trim().isNotEmpty()

    val hasAnyEntries: Boolean
        get() = unfinished.isNotEmpty() || downloaded.isNotEmpty() || sections.isNotEmpty()

    val isHoldingsReadable: Boolean
        get() = isAvailable && holdings == OfflineHoldingsState.READY

    val showsSearchAndSortBar: Boolean
        get() = isHoldingsReadable && (hasAnyEntries || isSearching)

    private val hasEntriesOrLoadedCatalog: Boolean
        get() = hasAnyEntries || listPhase == OfflineListPhase.LOADED

    val showsCountriesList: Boolean
        get() = isHoldingsReadable && isPrepared && hasEntriesOrLoadedCatalog

    val showCatalogRefreshFailure: Boolean
        get() = isHoldingsReadable &&
            isPrepared &&
            hasAnyEntries &&
            (
                listPhase == OfflineListPhase.FAILED ||
                    (isRetryingCatalogRefresh && listPhase == OfflineListPhase.LOADING)
                )
}
