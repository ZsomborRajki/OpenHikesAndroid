package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LibraryHistory
import app.openhikes.core.model.LibraryHistoryRowFigures
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The library's *History* switch, and the hiker's activities the list shows while it is on: what
 * Totals counts, newest first, a month to a section ([LibraryHistory]).
 *
 * ## The switch
 *
 * Kept in the home screen's saved state, so it stays as the hiker left it across a rotation, a
 * window turning the sheet into the side panel, a trip to a walk's summary and back, and the
 * system ending the app in the background. A launch starts with the hikes, as the iOS app's does:
 * the list is what the sheet is about, and the History a way to look at it.
 *
 * ## Reading
 *
 * Only while the switch is on and the list is shown: a hiker who never turns it on never pays for
 * the sweep, and nothing is read while the screen is stopped. A read is the store's sweep of every
 * hike and walk, so it runs again only once what the History lists may have changed
 * ([HikeRepository.libraryOutingsInvalidation]: a route, a walk, a hike added or deleted), never
 * for coming back to the screen, turning the switch back on, or a rename or a new color. Those
 * changes are watched from the first time the switch is on for as long as the screen lives, which
 * costs a query of a few columns per write and no sweep, so a change made while the list was away
 * is read when it comes back and nothing else is. The rows are matched to the hikes as they are now
 * off the main thread, so a rename shows without a read and a hike deleted since takes its rows
 * with it at once.
 *
 * The switch shows the tap at once, with the list last drawn while the hikes are matched again,
 * never a loading state: it is kept for that while the switch is off. A failed read says so, with
 * Try Again ([onRetry]), which is a loading state, because the hiker asked for one.
 *
 * Read as of the injected clock in the hiker's zone, as Totals is: the route asks again each
 * minute and whenever the clock, date or zone changes ([onTimeChanged]), and the history is read
 * again only once it has stopped being true, when an outing ahead begins, the clock is set back,
 * or the zone moves its months.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryHistoryViewModel internal constructor(
    private val hikeRepository: HikeRepository,
    private val clock: OpenHikesClock,
    private val zoneIdProvider: () -> ZoneId,
    private val defaultDispatcher: CoroutineDispatcher,
    private val savedState: SavedStateHandle,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    @Inject
    constructor(
        hikeRepository: HikeRepository,
        clock: OpenHikesClock,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
        savedState: SavedStateHandle,
        libraryStorage: LibraryStorage
    ) : this(hikeRepository, clock, ZoneId::systemDefault, defaultDispatcher, savedState, libraryStorage)

    private val isShown: StateFlow<Boolean> = savedState.getStateFlow(SHOWN_KEY, false)
    private val readState = MutableStateFlow<HistoryRead>(HistoryRead.Reading)
    private val retryTrigger = MutableStateFlow(0)
    private val timeTrigger = MutableStateFlow(0)

    /** The library's outings as last seen changing; null until the switch is first turned on. */
    private val libraryRevision = MutableStateFlow<Long?>(null)

    /** What the last read was asked for; on the main thread only. */
    private var lastReadKey: ReadKey? = null

    /** The list as last drawn, which the switch shows at once when it is turned back on. */
    private val drawnContent = MutableStateFlow<LibraryHistoryContent>(LibraryHistoryContent.Loading)

    val uiState: StateFlow<LibraryHistoryUiState> = isShown
        .flatMapLatest { shown -> if (shown) shownState() else flowOf(HIDDEN) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = LibraryHistoryUiState(isShown = isShown.value, content = drawnContent.value)
        )

    init {
        viewModelScope.launch {
            isShown.first { it }
            hikeRepository.libraryOutingsInvalidation.collect { revision -> libraryRevision.value = revision }
        }
    }

    fun onToggle() {
        savedState[SHOWN_KEY] = !isShown.value
    }

    fun onRetry() {
        readState.value = HistoryRead.Reading
        retryTrigger.value += 1
    }

    /**
     * The minute, the date, the clock or the zone may have changed while the list is shown: reads
     * again, without a loading state, only once the history has stopped being true.
     */
    fun onTimeChanged() {
        val history = (readState.value as? HistoryRead.Done)?.history ?: return
        val now = clock.nowEpochMillis()
        val outingHasBegun = history.refreshAtEpochMillis?.let { now >= it } ?: false
        val clockWentBack = now < history.asOfEpochMillis
        if (outingHasBegun || clockWentBack || zoneIdProvider() != history.zoneId) {
            timeTrigger.value += 1
        }
    }

    private fun shownState(): Flow<LibraryHistoryUiState> = channelFlow {
        // The tap shows at once, with the list as last drawn, before the hikes are matched again.
        send(LibraryHistoryUiState(isShown = true, content = drawnContent.value))
        launch {
            combine(libraryRevision.filterNotNull(), retryTrigger, timeTrigger) { revision, attempt, tick ->
                ReadKey(revision, attempt, tick)
            }.collectLatest { key ->
                if (key != lastReadKey) {
                    val result = hikeRepository.computeLibraryHistory(
                        asOfEpochMillis = clock.nowEpochMillis(),
                        zoneId = zoneIdProvider()
                    )
                    readState.value = result.fold(
                        onSuccess = { history -> HistoryRead.Done(history) },
                        onFailure = { HistoryRead.Failed }
                    )
                    lastReadKey = key
                }
            }
        }
        combine(readState, hikeRepository.hikes, libraryStorage.unavailability()) { read, hikes, isUnavailable ->
            if (isUnavailable) LibraryHistoryContent.Unavailable else contentOf(read, hikes)
        }
            .flowOn(defaultDispatcher)
            .collect { content ->
                drawnContent.value = content
                send(LibraryHistoryUiState(isShown = true, content = content))
            }
    }

    /** What a read was asked for: the library as it was, Try Again, and the time it was read for. */
    private data class ReadKey(val revision: Long, val attempt: Int, val tick: Int)

    private sealed interface HistoryRead {
        data object Reading : HistoryRead

        data object Failed : HistoryRead

        data class Done(val history: LibraryHistory) : HistoryRead
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val SHOWN_KEY = "library_history_shown"
        val HIDDEN = LibraryHistoryUiState(isShown = false)

        fun contentOf(read: HistoryRead, hikes: List<HikeSummary>): LibraryHistoryContent = when (read) {
            HistoryRead.Reading -> LibraryHistoryContent.Loading
            HistoryRead.Failed -> LibraryHistoryContent.Failed
            is HistoryRead.Done -> LibraryHistoryContent.Read(sectionsOf(read.history, hikes))
        }

        /** The months as the hikes now held can draw them, each row with its hike as it is now. */
        fun sectionsOf(history: LibraryHistory, hikes: List<HikeSummary>): List<LibraryHistoryMonthSection> {
            val byId = hikes.associateBy { it.id }
            return history.drawing(byId.keys).map { month ->
                LibraryHistoryMonthSection(
                    key = month.key,
                    yearMonth = month.yearMonth,
                    rows = month.entries.map { entry ->
                        LibraryHistoryRowState(
                            key = entry.key,
                            hike = byId.getValue(entry.hikeId),
                            walkId = entry.walk?.id,
                            figures = LibraryHistoryRowFigures.of(entry, history.zoneId)
                        )
                    }
                )
            }
        }
    }
}
