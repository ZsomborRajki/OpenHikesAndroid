package app.openhikes.feature.offlinemaps

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.ControlSaveOutcome
import app.openhikes.core.common.ControlSaves
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.toMapCountryOutline
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountryDirectoryBuilder
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineCountryGeometry
import app.openhikes.core.model.OfflineCountrySort
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.OfflineRemoval
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.hapticsOnChange
import app.openhikes.core.ui.navigation.OfflineMapsRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates Offline Maps catalog listing, search, sorting, *Extra Detail* / *Elevation Data*
 * toggles, per-country offers, map country outlines, map tap selection, and download actions.
 *
 * *Extra Detail*, *Elevation Data* and *Use the OpenHikes Map* are saved through [ControlSaves],
 * the way the hike sheet saves its switches: the newest tap wins, and a change that did not save is
 * kept in [OfflineMapsUiState.failedOptions] until the hiker tries again or dismisses it.
 *
 * Like the hike sheet's switches, *Extra Detail* and *Elevation Data* move under the hiker's finger
 * at once: while a change is being written they show the value asked for, so a second quick tap
 * undoes the first, and a slow write never leaves a switch that looks dead. Everything else waits
 * for the store: the download sizes and the add or remove offers follow the stored value, and a
 * download started meanwhile waits for the write (see [OfflineCountryRepository.setIncludesDetail]).
 * A refused write puts the switch back on the stored value. Both switches read what they show from
 * [ControlSaves.shownValues] alone, never from this screen's own read of the store, so a switch
 * never shows an older value than the one asked for.
 *
 * *Cancel Download*, *Delete* and *Remove …* go through [OfflineMapsRemovals], also in the
 * application's scope; one that could not change the list on disk is kept in
 * [OfflineMapsUiState.failedRemovals] for as long as what it was about is still there.
 */
@Suppress("TooManyFunctions", "LongParameterList")
@HiltViewModel(assistedFactory = OfflineMapsViewModel.Factory::class)
class OfflineMapsViewModel @AssistedInject constructor(
    @Assisted private val overMap: Boolean,
    private val offlineCountryRepository: OfflineCountryRepository,
    private val userSettingsRepository: UserSettingsRepository,
    firstRunTipsRepository: FirstRunTipsRepository,
    private val mapClaimCoordinator: MapClaimCoordinator,
    locationFeed: LocationFeed,
    launchConfigHolder: LaunchConfigHolder,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope applicationScope: CoroutineScope
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(overMap: Boolean): OfflineMapsViewModel
    }

    private val routeKey = OfflineMapsRoute(overMap = overMap)
    private val revealTickCounter = AtomicLong(0L)

    /**
     * Captured once when the screen opens so live GPS drift never reorders rows while browsing.
     */
    private val initialUserLocation: GeoCoordinate? = resolveInitialLocation(locationFeed, launchConfigHolder)
    private val availableSorts: List<OfflineCountrySort> = if (initialUserLocation != null) {
        listOf(OfflineCountrySort.NEAREST, OfflineCountrySort.NAME, OfflineCountrySort.LARGEST)
    } else {
        listOf(OfflineCountrySort.NAME, OfflineCountrySort.LARGEST)
    }

    private val sortState = MutableStateFlow(availableSorts.first())
    private val searchQueryState = MutableStateFlow("")

    /** The search as it is typed. [uiState] repeats it once the list for it is built. */
    val searchQuery: StateFlow<String> = searchQueryState.asStateFlow()

    private val selectedCountryIdState = MutableStateFlow<String?>(null)
    private val expandedGroupsState = MutableStateFlow<Set<String>>(emptySet())
    private val scrollRevealState = MutableStateFlow<Pair<String?, Long>>(null to 0L)
    internal val countryHaptics = scrollRevealState.hapticsOnChange(InteractionHaptic.TARGET_HIT)
    private val retryingHoldingsState = MutableStateFlow(false)
    private val retryingCatalogState = MutableStateFlow(false)

    private val optionSaves = ControlSaves(
        scope = applicationScope,
        writers = mapOf<OfflineMapsOption, suspend (Boolean) -> ControlSaveOutcome>(
            OfflineMapsOption.EXTRA_DETAIL to ::saveIncludesDetail,
            OfflineMapsOption.ELEVATION_DATA to ::saveIncludesElevation,
            // Use the OpenHikes Map only ever asks for one value.
            OfflineMapsOption.OPENHIKES_MAP to { _ -> saveOpenHikesMap() }
        )
    )

    private val removals = OfflineMapsRemovals(scope = applicationScope, repository = offlineCountryRepository)

    private val changesState = combine(
        optionSaves.failedControls,
        optionSaves.shownValues,
        removals.failed
    ) { failedOptions, shownOptions, failedRemovals ->
        UnsavedChanges(failedOptions, shownOptions, failedRemovals)
    }

    private val revealAndRetryState = combine(scrollRevealState, retryingCatalogState) { reveal, retry ->
        Triple(reveal.first, reveal.second, retry)
    }

    private val controlsState = combine(
        sortState,
        searchQueryState,
        selectedCountryIdState,
        expandedGroupsState,
        revealAndRetryState
    ) { sort, query, selectedId, expanded, revealAndRetry ->
        OfflineControlsSnapshot(
            sort = sort,
            searchQuery = query,
            selectedCountryId = selectedId,
            expandedGroups = expanded,
            scrollRevealCountryId = revealAndRetry.first,
            scrollRevealTick = revealAndRetry.second,
            isRetryingCatalogRefresh = revealAndRetry.third
        )
    }

    private val settingsState = userSettingsRepository.userSettings.catch { exception ->
        if (exception is IOException) emit(UserSettings()) else throw exception
    }

    private val countriesState = MutableStateFlow(OfflineMapsCountriesState(offlineCountryRepository.state.value))

    val uiState: StateFlow<OfflineMapsUiState> = combine(
        countriesState,
        settingsState,
        controlsState,
        changesState
    ) { countries, settings, controls, changes ->
        val repoState = countries.snapshot
        val stored = buildOfflineMapsUiState(
            repoState = repoState,
            settings = settings,
            controls = controls,
            initialUserLocation = initialUserLocation,
            availableSorts = availableSorts
        )
        stored.copy(
            includesDetail = changes.shownOptions[OfflineMapsOption.EXTRA_DETAIL] ?: stored.includesDetail,
            includesElevation = changes.shownOptions[OfflineMapsOption.ELEVATION_DATA] ?: stored.includesElevation,
            failedOptions = changes.failedOptions,
            failedRemovals = changes.failedRemovals.map { repoState.noticeFor(it) },
            downloadWrittenBytes = countries.writtenBytes
        )
    }
        .flowOn(defaultDispatcher)
        // Disable Try Again on Main as soon as onRefresh starts ignoring duplicate taps.
        // A failed local read leaves holdings unchanged, and rebuilding the directory can lag.
        .combine(retryingHoldingsState) { state, reading ->
            if (reading) state.copy(isRetryingHoldingsRead = true) else state
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = OfflineMapsUiState(
                sort = availableSorts.first(),
                availableSorts = availableSorts
            )
        )

    init {
        firstRunTipsRepository.markUsed(FirstRunTip.OFFLINE_MAPS)
        viewModelScope.launch {
            offlineCountryRepository.state.collect { snapshot ->
                countriesState.value = countriesState.value.withSnapshot(snapshot)
            }
        }
        viewModelScope.launch {
            if (offlineCountryRepository.state.value.holdings == OfflineHoldingsState.UNREADABLE) {
                offlineCountryRepository.start()
            }
            if (offlineCountryRepository.state.value.holdings == OfflineHoldingsState.READY) {
                offlineCountryRepository.refreshCatalog()
            }
        }
        if (overMap) {
            startMapCoordination()
        }
        observeStoredOptions()
        viewModelScope.launch {
            offlineCountryRepository.state.collect(removals::onHoldingsChanged)
        }
    }

    override fun onCleared() {
        if (overMap) {
            mapClaimCoordinator.releaseClaim(routeKey)
        }
    }

    fun onSearchQueryChange(query: String) {
        searchQueryState.value = query
    }

    fun onSortChange(sort: OfflineCountrySort) {
        if (sort in availableSorts) {
            sortState.value = sort
        }
    }

    fun onToggleGroup(groupId: String) {
        expandedGroupsState.update { current ->
            if (groupId in current) current - groupId else current + groupId
        }
    }

    fun onSelectCountry(countryId: String) {
        selectedCountryIdState.value = countryId
        if (!overMap) return
        val country = offlineCountryRepository.state.value.listedCountries
            .firstOrNull { it.id == countryId }
            ?: return
        val bounds = OfflineCountryGeometry.framingBoundingBox(country)
        mapClaimCoordinator.requestCameraCommand(
            routeKey = routeKey,
            command = MapCameraCommand.FitBounds(
                id = mapClaimCoordinator.nextCommandId(),
                bounds = bounds
            )
        )
    }

    /**
     * Asks for [enabled], the opposite of what the switch shows, which during a write is the value
     * asked for: the newest tap wins.
     */
    fun onSetIncludesDetail(enabled: Boolean) {
        optionSaves.save(OfflineMapsOption.EXTRA_DETAIL, enabled)
    }

    fun onSetIncludesElevation(enabled: Boolean) {
        optionSaves.save(OfflineMapsOption.ELEVATION_DATA, enabled)
    }

    fun onUseOpenHikesMap() {
        optionSaves.save(OfflineMapsOption.OPENHIKES_MAP, true)
    }

    /** Saves again each option that failed, with the value the hiker last asked for. */
    fun onRetryFailedOptions() {
        optionSaves.retryFailed()
    }

    fun onDismissFailedOptions() {
        optionSaves.dismissFailures()
    }

    fun onExtend(countryId: String) {
        viewModelScope.launch {
            offlineCountryRepository.extendCountry(countryId)
        }
    }

    fun onTrim(countryId: String) {
        removals.trim(countryId)
    }

    fun onDownload(countryId: String) {
        viewModelScope.launch {
            offlineCountryRepository.downloadCountry(countryId)
        }
    }

    fun onRetry(countryId: String) {
        viewModelScope.launch {
            offlineCountryRepository.retryDownload(countryId)
        }
    }

    fun onRepair(countryId: String) {
        viewModelScope.launch {
            offlineCountryRepository.repairCountry(countryId)
        }
    }

    fun onCancel(countryId: String) {
        removals.cancel(countryId)
    }

    fun onDelete(countryId: String) {
        removals.delete(countryId)
    }

    /** Tries again each cancel or removal that failed, as far as what it was about is still there. */
    fun onRetryFailedRemovals() {
        removals.retryFailed()
    }

    fun onDismissFailedRemovals() {
        removals.dismissFailures()
    }

    fun onRefresh() {
        if (retryingHoldingsState.value || retryingCatalogState.value) return
        val wasUnreadable = offlineCountryRepository.state.value.holdings == OfflineHoldingsState.UNREADABLE
        if (wasUnreadable) {
            retryingHoldingsState.value = true
        } else {
            retryingCatalogState.value = true
        }
        viewModelScope.launch {
            try {
                if (wasUnreadable) {
                    try {
                        offlineCountryRepository.start()
                    } finally {
                        retryingHoldingsState.value = false
                    }
                    if (offlineCountryRepository.state.value.holdings == OfflineHoldingsState.READY) {
                        retryingCatalogState.value = true
                        offlineCountryRepository.refreshCatalog()
                    }
                } else {
                    offlineCountryRepository.refreshCatalog()
                }
            } finally {
                retryingHoldingsState.value = false
                retryingCatalogState.value = false
            }
        }
    }

    private suspend fun saveIncludesDetail(enabled: Boolean): ControlSaveOutcome =
        offlineCountryRepository.setIncludesDetail(enabled).toSaveOutcome()

    private suspend fun saveIncludesElevation(enabled: Boolean): ControlSaveOutcome =
        offlineCountryRepository.setIncludesElevation(enabled).toSaveOutcome()

    private suspend fun saveOpenHikesMap(): ControlSaveOutcome = try {
        userSettingsRepository.useOpenHikesMap()
        ControlSaveOutcome.SAVED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ControlSaveOutcome.FAILED
    }

    /**
     * Tells [optionSaves] what is stored, and drops a failed *Use the OpenHikes Map* once the map
     * style changes some other way (Map Modes): trying again would undo the hiker's newer choice.
     */
    private fun observeStoredOptions() {
        viewModelScope.launch {
            offlineCountryRepository.state
                .map { it.includesDetail to it.includesElevation }
                .distinctUntilChanged()
                .collect { (detail, elevation) ->
                    optionSaves.onStored(OfflineMapsOption.EXTRA_DETAIL, detail)
                    optionSaves.onStored(OfflineMapsOption.ELEVATION_DATA, elevation)
                }
        }
        viewModelScope.launch {
            settingsState
                .map { MapStyleCatalog.style(it.mapStyleId).id }
                .distinctUntilChanged()
                .drop(1)
                .collect { optionSaves.dismissFailure(OfflineMapsOption.OPENHIKES_MAP) }
        }
    }

    private fun startMapCoordination() {
        viewModelScope.launch {
            combine(countriesState, selectedCountryIdState) { countries, selectedId ->
                val repoState = countries.snapshot
                repoState.listedCountries.map { country ->
                    country.toMapCountryOutline(
                        isInstalled = repoState.isDrawn(country.id),
                        isSelected = country.id == selectedId
                    )
                }
            }.collect { outlines ->
                mapClaimCoordinator.registerClaim(
                    MapClaim(
                        routeKey = routeKey,
                        depth = INITIAL_CLAIM_DEPTH,
                        countryOutlines = outlines
                    )
                )
            }
        }
        viewModelScope.launch {
            mapClaimCoordinator.pendingMapTap.collect { event ->
                val tap = event ?: return@collect
                if (mapClaimCoordinator.activeClaim.value?.routeKey != routeKey) return@collect
                mapClaimCoordinator.consumeMapTap(tap.id)
                val match = offlineCountryRepository.state.value.listedCountries.firstOrNull { country ->
                    country.contains(longitude = tap.coordinate.longitude, latitude = tap.coordinate.latitude)
                } ?: return@collect
                selectedCountryIdState.value = match.id
                val currentQuery = searchQueryState.value
                if (currentQuery.isNotBlank()) {
                    val visibleInSearch = OfflineCountryDirectoryBuilder
                        .search(offlineCountryRepository.state.value, currentQuery)
                        .any { it.country.id == match.id }
                    if (!visibleInSearch) {
                        searchQueryState.value = ""
                    }
                }
                match.group?.let { parent ->
                    expandedGroupsState.update { it + parent }
                }
                scrollRevealState.value = match.id to revealTickCounter.incrementAndGet()
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_CLAIM_DEPTH = 1
    }
}

private fun Boolean.toSaveOutcome(): ControlSaveOutcome =
    if (this) ControlSaveOutcome.SAVED else ControlSaveOutcome.FAILED

/**
 * Keeps each progress flow paired with its download snapshot. A phase change or new attempt starts
 * a fresh flow at its own byte count. A row still showing the previous snapshot keeps its last count
 * until the new snapshot is ready, including when a download ends and leaves the list.
 */
private class OfflineMapsCountriesState(
    val snapshot: OfflineCountriesState,
    val writtenBytes: Map<String, MutableStateFlow<Long>> =
        snapshot.downloads.mapValues { (_, download) -> MutableStateFlow(download.writtenBytes) }
) {
    fun withSnapshot(next: OfflineCountriesState): OfflineMapsCountriesState {
        val sameDownloads = snapshot.downloads.keys == next.downloads.keys &&
            next.downloads.all { (id, download) -> snapshot.downloads[id].isSameExceptWrittenBytes(download) }
        if (sameDownloads && snapshot.copy(downloads = next.downloads) == next) {
            next.downloads.forEach { (id, download) ->
                writtenBytes.getValue(id).value = download.writtenBytes
            }
            return this
        }
        val nextWrittenBytes = next.downloads.mapValues { (id, download) ->
            if (snapshot.downloads[id].isSameExceptWrittenBytes(download)) {
                writtenBytes.getValue(id).apply { value = download.writtenBytes }
            } else {
                MutableStateFlow(download.writtenBytes)
            }
        }
        return OfflineMapsCountriesState(next, nextWrittenBytes)
    }

    private fun OfflineCountryDownload?.isSameExceptWrittenBytes(other: OfflineCountryDownload): Boolean =
        this === other || this?.copy(writtenBytes = other.writtenBytes) == other
}

private data class UnsavedChanges(
    val failedOptions: Set<OfflineMapsOption>,
    /** What *Extra Detail* and *Elevation Data* show, from [ControlSaves.shownValues]. */
    val shownOptions: Map<OfflineMapsOption, Boolean>,
    val failedRemovals: List<OfflineRemoval>
)

/** What the notice says about [removal]: the area by name, and whether its download goes on. */
private fun OfflineCountriesState.noticeFor(removal: OfflineRemoval): OfflineRemovalNotice {
    val id = removal.countryId
    val country = installed[id]?.country ?: downloads[id]?.country ?: listedCountries.firstOrNull { it.id == id }
    return OfflineRemovalNotice(
        kind = removal.kind,
        countryName = country?.fullName() ?: id,
        extras = removal.extras,
        downloadGoesOn = downloads[id]?.let { it.phase != OfflineDownloadPhase.FAILED } == true
    )
}

private data class OfflineControlsSnapshot(
    val sort: OfflineCountrySort,
    val searchQuery: String,
    val selectedCountryId: String?,
    val expandedGroups: Set<String>,
    val scrollRevealCountryId: String?,
    val scrollRevealTick: Long,
    val isRetryingCatalogRefresh: Boolean
)

private fun buildOfflineMapsUiState(
    repoState: OfflineCountriesState,
    settings: UserSettings,
    controls: OfflineControlsSnapshot,
    initialUserLocation: GeoCoordinate?,
    availableSorts: List<OfflineCountrySort>
): OfflineMapsUiState {
    val directory = OfflineCountryDirectoryBuilder.build(
        state = repoState,
        sort = controls.sort,
        userLocation = initialUserLocation
    )
    val searchResults = if (controls.searchQuery.isNotBlank()) {
        OfflineCountryDirectoryBuilder.search(repoState, controls.searchQuery)
    } else {
        emptyList()
    }
    val activeStyle = MapStyleCatalog.style(settings.mapStyleId)
    val activeStyleId = activeStyle.id
    val additions = buildMap {
        for (countryId in repoState.installed.keys) {
            repoState.addition(countryId)?.let { put(countryId, it) }
        }
    }
    val removals = buildMap {
        for (countryId in repoState.installed.keys) {
            repoState.removal(countryId)?.let { put(countryId, it) }
        }
    }
    return OfflineMapsUiState(
        isAvailable = repoState.isAvailable,
        isPrepared = repoState.isPrepared,
        holdings = repoState.holdings,
        listPhase = repoState.listPhase,
        isRetryingCatalogRefresh = controls.isRetryingCatalogRefresh,
        sort = controls.sort,
        availableSorts = availableSorts,
        searchQuery = controls.searchQuery,
        includesDetail = repoState.includesDetail,
        includesElevation = repoState.includesElevation,
        showUseOpenHikesBanner = !activeStyle.supportsOfflineCountries,
        activeMapStyleId = activeStyleId,
        selectedCountryId = controls.selectedCountryId,
        expandedGroups = controls.expandedGroups,
        unfinished = directory.unfinished,
        downloaded = directory.downloaded,
        sections = directory.sections,
        searchResults = searchResults,
        installed = repoState.installed,
        downloads = repoState.downloads,
        additions = additions,
        removals = removals,
        unopenable = repoState.unopenable,
        installedByteCount = repoState.installedByteCount,
        scrollRevealCountryId = controls.scrollRevealCountryId,
        scrollRevealTick = controls.scrollRevealTick
    )
}

private fun resolveInitialLocation(locationFeed: LocationFeed, launchConfigHolder: LaunchConfigHolder): GeoCoordinate? {
    val config = launchConfigHolder.current.value
    return if (config.enableSimulatedLocation && config.mapStart != null) {
        config.mapStart
    } else {
        // Only sorts the list and picks what is nearby, both on the phone.
        locationFeed.lastKnownCoordinate(staysOnPhone = true)
    }
}
