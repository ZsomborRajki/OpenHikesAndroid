package app.openhikes.feature.hikes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Computes yearly, prior-year, monthly, and all-time hiking totals off-main when opened and
 * refreshes automatically whenever saved hikes, route chunks, or walks change (for example,
 * trimming a leading pause across New Year, renaming, or deleting a hike), while surfacing
 * explicit retry on read failures.
 *
 * Totals are summed as of the injected clock's now in the injected zone, so an outing that
 * begins later is not counted yet. When the screen is shown again after the moment the
 * figures name ([app.openhikes.core.model.LibraryTotals.refreshAtEpochMillis]: an outing
 * ahead beginning, or a new month or year), after the hiker's zone has changed (which moves
 * every year and month edge), or after the clock has been set back before the moment they were
 * summed at (which would leave outings and months counted that have not begun by the new now),
 * they are summed again without a loading state. While the screen stays shown, the route asks
 * again each minute and whenever the clock, date, or zone changes ([onTimeChanged]), so a new
 * month, or a day that reaches another of last year's outings, shows without leaving the screen.
 */
@HiltViewModel
class LibraryTotalsViewModel internal constructor(
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock,
    private val zoneIdProvider: () -> ZoneId,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    @Inject
    constructor(
        hikeRepository: HikeRepository,
        userSettingsRepository: UserSettingsRepository,
        clock: OpenHikesClock,
        libraryStorage: LibraryStorage
    ) : this(hikeRepository, userSettingsRepository, clock, ZoneId::systemDefault, libraryStorage)

    private val loadState = MutableStateFlow<LibraryTotalsLoadState>(LibraryTotalsLoadState.Loading)
    private val retryTrigger = MutableStateFlow(0)
    private val timeTrigger = MutableStateFlow(0)

    /** The zone the loaded totals were summed in; read and written on the main thread. */
    private var summedZoneId: ZoneId? = null

    private val settingsFlow = userSettingsRepository.userSettings.catch { exception ->
        if (exception is IOException) {
            emit(UserSettings())
        } else {
            throw exception
        }
    }

    val uiState: StateFlow<LibraryTotalsUiState> = combine(
        loadState,
        settingsFlow
    ) { state, settings ->
        LibraryTotalsUiState(
            loadState = state,
            distanceUnit = settings.distanceUnit
        )
    }.onStart {
        refreshIfTimeHasMovedOn()
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = LibraryTotalsUiState()
    )

    init {
        observeTotalsRefresh()
    }

    fun onRetry() {
        loadState.value = LibraryTotalsLoadState.Loading
        retryTrigger.value += 1
    }

    /**
     * The minute, the date, the clock, or the zone may have changed while the screen is shown:
     * sums again, without a loading state, only once the figures have stopped being true.
     */
    fun onTimeChanged() {
        refreshIfTimeHasMovedOn()
    }

    internal val recordsToOpen = HikeNavigationResults<HikeId>()

    fun onOpenRecordHike(hikeId: HikeId) {
        viewModelScope.launch {
            if (hikeRepository.observeHike(hikeId).first() != null) {
                recordsToOpen.publish(hikeId)
            }
        }
    }

    private fun observeTotalsRefresh() {
        viewModelScope.launch {
            if (!libraryStorage.isDurable()) {
                loadState.value = LibraryTotalsLoadState.Unavailable
                return@launch
            }
            combine(hikeRepository.totalsInvalidation, retryTrigger, timeTrigger) { revision, attempt, tick ->
                Triple(revision, attempt, tick)
            }.collectLatest {
                val zoneId = zoneIdProvider()
                val result = hikeRepository.computeLibraryTotals(
                    asOfEpochMillis = clock.nowEpochMillis(),
                    zoneId = zoneId
                )
                summedZoneId = zoneId
                loadState.value = result.fold(
                    onSuccess = { totals -> LibraryTotalsLoadState.Loaded(totals) },
                    onFailure = { LibraryTotalsLoadState.Error }
                )
            }
        }
    }

    private fun refreshIfTimeHasMovedOn() {
        val loaded = loadState.value as? LibraryTotalsLoadState.Loaded ?: return
        val now = clock.nowEpochMillis()
        val timeHasPassed = now >= loaded.totals.refreshAtEpochMillis
        val clockWentBack = now < loaded.totals.asOfEpochMillis
        if (timeHasPassed || clockWentBack || zoneIdProvider() != summedZoneId) {
            timeTrigger.value += 1
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
