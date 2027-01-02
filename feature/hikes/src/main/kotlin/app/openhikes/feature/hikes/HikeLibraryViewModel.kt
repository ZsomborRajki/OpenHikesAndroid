package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.unavailability
import app.openhikes.core.data.HikeLinkRepository
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeLineSketch
import app.openhikes.core.model.HikeLineSketchCache
import app.openhikes.core.model.HikeListOrder
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.outlinesByHike
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates the hike library list, sorting, custom reordering, background Hilliest elevation
 * validation, GPX import flow (asking which tracks of a multi-track file to keep, then reporting
 * what was imported and left out), and delete confirmation state.
 *
 * Several files can be picked at once ([GpxImportBatch]): they are read one after another, with
 * their progress and a Stop that keeps what is done, and said in one summary. The hikes picked
 * files kept are handed to [GpxImportLandings] as one landing, which opens one on the map as long
 * as the hiker chose nothing else while the files were read: the moment they picked them is claimed
 * from [MapFocusGate] when the picker answers, so the trip to the picker and back is not a move.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions")
class HikeLibraryViewModel @Inject constructor(
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    mapClaimCoordinator: MapClaimCoordinator,
    private val routeHighlightState: RouteHighlightState,
    private val mapFocusGate: MapFocusGate,
    private val importLandings: GpxImportLandings,
    private val hikeLinks: HikeLinkRepository,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    private val savedState: SavedStateHandle,
    libraryStorage: LibraryStorage = LibraryStorage.Durable
) : ViewModel() {
    // A batch the system ended the app in the middle of is not resumed, but said: what it kept,
    // and how many files it never got to.
    private val importStatus = MutableStateFlow(
        ImportStatus(summary = decodeBatchSummary(savedState.get<String>(BATCH_IN_FLIGHT_KEY)))
    ).also { savedState.remove<String>(BATCH_IN_FLIGHT_KEY) }
    private val trackChoice = GpxTrackChoiceHolder()
    val isImporting: Boolean get() = importStatus.value.isImporting

    private var runningBatch: GpxImportBatch? = null
    private val actionErrorState = MutableStateFlow<String?>(null)
    private val pendingDeleteHikeState = MutableStateFlow<HikeSummary?>(null)
    private val isReorderingState = MutableStateFlow(false)
    private val orderActions = Channel<OrderAction>(Channel.UNLIMITED)
    private var moveRun = MoveRun()
    private val localeState = MutableStateFlow(Locale.getDefault())

    private val settingsFlow = userSettingsRepository.userSettings.catch { exception ->
        if (exception is IOException) {
            emit(UserSettings())
        } else {
            throw exception
        }
    }

    private val importState = combine(importStatus, trackChoice.state) { status, choice ->
        status.copy(trackChoice = choice)
    }

    private val pendingDelete = pendingDeleteHikeState.flatMapLatest { hike ->
        if (hike == null) flowOf(null) else hikeLinks.observeHasLinks(hike.id).map { PendingDelete(hike, hasLink = it) }
    }

    private val retryingLinks = MutableStateFlow(false)
    private val linkRemoval = combine(hikeLinks.pendingStops, retryingLinks) { pending, retrying ->
        when {
            !pending -> HikeLibraryUiState.LinkRemoval.NONE
            retrying -> HikeLibraryUiState.LinkRemoval.RETRYING
            else -> HikeLibraryUiState.LinkRemoval.PENDING
        }
    }

    private val dialogAndModeState = combine(
        importState,
        actionErrorState,
        pendingDelete,
        isReorderingState,
        linkRemoval
    ) { importing, actionError, pendingDelete, isReordering, removal ->
        TransientLibraryState(
            importing = importing,
            actionError = actionError,
            pendingDelete = pendingDelete,
            linkRemoval = removal,
            isReordering = isReordering
        )
    }

    private val activityState = combine(
        recordingController.state.map { session ->
            session.sessionId?.takeIf { session.isActive }?.let(::HikeId)
        }.distinctUntilChanged(),
        trailWalkController.sessionState,
        mapClaimCoordinator.activeClaim
    ) { recordingHikeId, walkSession, activeClaim ->
        ActivityProjection(
            recordingHikeId = recordingHikeId,
            walkedHikeId = walkSession.walkedHikeId,
            walkedPhase = walkSession.phase,
            selectedHikeId = activeClaim?.selectedHikeId
        )
    }

    /**
     * The hikes in their order, with what they were arranged from, so the order and the sort named
     * above it always reach the screen together. Sorting a long library stays off the main thread,
     * and apart from the rest of the state, which a tap changes at once.
     */
    private val arrangedLibrary = combine(
        hikeRepository.hikes,
        settingsFlow,
        activityState,
        localeState
    ) { rawHikes, settings, activity, locale ->
        ArrangedLibrary(
            hikes = HikeListOrder.arrange(
                hikes = rawHikes,
                activeHikeId = activity.activeHikeId,
                sort = settings.hikeListSort,
                locale = locale
            ),
            isCustomOrder = HikeListOrder.isCustom(rawHikes),
            settings = settings,
            activity = activity
        )
    }.flowOn(defaultDispatcher)

    val uiState: StateFlow<HikeLibraryUiState> = combine(
        arrangedLibrary,
        dialogAndModeState,
        libraryStorage.unavailability()
    ) { arranged, transient, isLibraryUnavailable ->
        val settings = arranged.settings
        val activity = arranged.activity
        val activeHikeId = activity.activeHikeId
        val effectiveReordering = transient.isReordering && movableHikeCount(arranged.hikes, activeHikeId) > 1
        HikeLibraryUiState(
            hikes = arranged.hikes,
            distanceUnit = settings.distanceUnit,
            driveSyncEnabled = settings.driveSyncEnabled,
            sort = settings.hikeListSort,
            isCustomOrder = arranged.isCustomOrder,
            isReordering = effectiveReordering,
            activeHikeId = activeHikeId,
            recordingHikeId = activity.recordingHikeId,
            selectedHikeId = activity.selectedHikeId,
            walkedHikeId = activity.walkedHikeId,
            walkedPhase = activity.walkedPhase,
            isImporting = transient.importing.isImporting,
            importError = transient.importing.importError,
            importPickerFailures = transient.importing.pickerFailures,
            importReport = transient.importing.importReport,
            importProgress = transient.importing.progress,
            importSummary = transient.importing.summary,
            trackChoice = transient.importing.trackChoice,
            actionError = transient.actionError,
            pendingDeleteHike = transient.pendingDelete?.hike,
            linkRemoval = transient.linkRemoval,
            pendingDeleteHasLink = transient.pendingDelete?.hasLink == true,
            isLibraryUnavailable = isLibraryUnavailable
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = HikeLibraryUiState(isLoaded = false)
    )

    private val moveFeedback = InteractionHaptics()
    internal val moveHaptics = moveFeedback.changes

    private val lineSketches = HikeLineSketchCache.forLibrary()

    /**
     * Each hike's row line, fitted off the main thread from the outlines the library already
     * thins for the map. Kept apart from [uiState] so a line landing redraws only its own row's
     * tile, never the list.
     */
    val rowLines: StateFlow<Map<HikeId, HikeLineSketch>> = hikeRepository.libraryLines
        .map { lines -> lineSketches.sketches(lines.outlinesByHike()) }
        .flowOn(defaultDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = emptyMap()
        )

    init {
        observeElevationValidation()
        observeOrderActions()
    }

    private fun observeOrderActions() {
        viewModelScope.launch {
            // The last order saved here, which the library read a moment later may not show yet.
            var savedOrder: List<HikeId>? = null
            for (action in orderActions) {
                when (action) {
                    is OrderAction.Move -> if (!action.run.hasFailed) {
                        val result = hikeRepository.saveCustomHikeOrder(action.orderedIds)
                        if (result.isSuccess) {
                            savedOrder = action.orderedIds
                            moveFeedback.signal(InteractionHaptic.MOVED)
                            actionErrorState.value = null
                        } else {
                            action.run.hasFailed = true
                            if (moveRun === action.run) moveRun = MoveRun(savedOrder)
                            actionErrorState.value = SORT_ERROR_KEY
                        }
                    }
                    is OrderAction.SelectSort -> {
                        if (applyBuiltInSort(action.sort, hasSavedCustomOrder = savedOrder != null)) savedOrder = null
                    }
                }
            }
        }
    }

    /** Returns whether the hiker's own order is gone, so that [sort] is what arranges the list. */
    private suspend fun applyBuiltInSort(sort: HikeListSort, hasSavedCustomOrder: Boolean): Boolean {
        val needsClear = hasSavedCustomOrder || HikeListOrder.isCustom(hikeRepository.hikes.first())
        if (needsClear) {
            val clearResult = hikeRepository.clearCustomHikeOrder()
            if (clearResult.isFailure) {
                actionErrorState.value = SORT_ERROR_KEY
                return false
            }
        }
        return try {
            userSettingsRepository.setHikeListSort(sort)
            actionErrorState.value = null
            true
        } catch (_: IOException) {
            actionErrorState.value = SORT_ERROR_KEY
            true
        }
    }

    private fun observeElevationValidation() {
        viewModelScope.launch {
            combine(
                settingsFlow.map { it.hikeListSort }.distinctUntilChanged(),
                hikeRepository.hikes.map { list ->
                    HikeListOrder.isCustom(list) to list.map { it.id }
                }.distinctUntilChanged()
            ) { sort, (isCustom, hikeIds) ->
                if (isCustom || !sort.needsElevation) emptyList() else hikeIds
            }
                .distinctUntilChanged()
                .collectLatest { candidateIds ->
                    if (candidateIds.isNotEmpty()) {
                        hikeRepository.validateElevationMetrics(candidateIds)
                    }
                }
        }
    }

    /** The language on screen, which names are sorted by: this outlives the activity a new one restarts. */
    fun onLocaleShown(locale: Locale) {
        localeState.value = locale
    }

    fun onSelectSort(sort: HikeListSort) {
        isReorderingState.value = false
        moveRun = MoveRun()
        orderActions.trySend(OrderAction.SelectSort(sort))
    }

    fun onEnterReorderMode() {
        val current = uiState.value
        if (movableHikeCount(current.hikes, current.activeHikeId) > 1) {
            isReorderingState.value = true
        }
    }

    private fun movableHikeCount(hikes: List<HikeSummary>, activeHikeId: HikeId?): Int =
        if (activeHikeId != null && hikes.any { it.id == activeHikeId }) hikes.size - 1 else hikes.size

    fun onExitReorderMode() {
        isReorderingState.value = false
    }

    /**
     * Moves [hikeId] by [offset] places in the newest order asked for, which the list only shows
     * once it has been saved and read back.
     */
    fun onMoveHike(hikeId: HikeId, offset: Int) {
        val current = uiState.value
        val newest = moveRun.order?.let { HikeListOrder.placed(current.hikes, it, current.activeHikeId) }
            ?: current.hikes
        val fromIndex = newest.indexOfFirst { it.id == hikeId }
        val nextIds = HikeListOrder.move(
            displayed = newest,
            fromIndex = fromIndex,
            toIndex = fromIndex + offset,
            activeHikeId = current.activeHikeId
        ) ?: return
        moveRun.order = nextIds
        orderActions.trySend(OrderAction.Move(nextIds, moveRun))
    }

    /**
     * Imports the files picked in one trip to the picker, one after another, and hands every hike
     * they kept to [GpxImportLandings] as one landing once the last is done or the hiker stops.
     * One file says its outcome as a lone import always has; several say theirs in one summary.
     * None is a picker closed with nothing picked, which still opened.
     */
    fun onImportGpxUris(uriStrings: List<String>) {
        importStatus.update { it.copy(pickerFailures = 0) }
        if (isImporting || uriStrings.isEmpty()) return
        val focus = mapFocusGate.claim(
            activityUnderWay(recordingController.state.value, trailWalkController.sessionState.value)
        )
        val batch = GpxImportBatch(uriStrings)
        runningBatch = batch
        importStatus.value = ImportStatus(isImporting = true)
        if (!batch.isSingleFile) savedState[BATCH_IN_FLIGHT_KEY] = encodeBatchSummary(batch.summaryBeforeStart())
        viewModelScope.launch {
            val outcome = batch.run(
                scope = viewModelScope,
                nameOf = hikeRepository::documentDisplayName,
                import = { uri -> hikeRepository.importGpxUri(uri, trackChoice) },
                onFileStarted = { progress ->
                    if (progress.total > 1) importStatus.update { it.copy(progress = progress) }
                },
                onFileDone = { soFar ->
                    if (!batch.isSingleFile) savedState[BATCH_IN_FLIGHT_KEY] = encodeBatchSummary(soFar)
                }
            )
            savedState.remove<String>(BATCH_IN_FLIGHT_KEY)
            val single = outcome.results.singleOrNull()?.result?.takeIf { batch.isSingleFile }
            importStatus.value = when {
                single is GpxImportResult.Success -> ImportStatus(importReport = GpxImportReport.of(single))
                single is GpxImportResult.Failure -> ImportStatus(importError = single.reason)
                batch.isSingleFile -> ImportStatus()
                else -> ImportStatus(summary = outcome.summary)
            }
            runningBatch = null
            val hikes = outcome.landingHikes
            if (hikes.isNotEmpty()) importLandings.land(GpxImportLanding(focus, hikes))
        }
    }

    /** Nothing on the phone opened a file picker for *Import GPX*, so no import begins. */
    fun onImportPickerUnavailable() {
        importStatus.update { it.copy(importError = null, pickerFailures = it.pickerFailures + 1) }
    }

    /** Stops the import under way, keeping the files already imported. */
    fun onStopImport() {
        runningBatch?.stop()
    }

    fun onToggleImportTrack(index: Int) {
        trackChoice.toggle(index)
    }

    fun onConfirmTrackChoice() {
        trackChoice.confirm()
    }

    fun onCancelTrackChoice() {
        trackChoice.cancel()
    }

    fun onDismissImportError() {
        importStatus.update { it.copy(importError = null, pickerFailures = 0) }
    }

    fun onDismissImportReport() {
        importStatus.update { it.copy(importReport = null) }
    }

    fun onDismissImportSummary() {
        importStatus.update { it.copy(summary = null) }
    }

    fun onDismissActionError() {
        actionErrorState.value = null
    }

    fun onRetryLinkRemoval() {
        if (!retryingLinks.compareAndSet(expect = false, update = true)) return
        hikeLinks.retryPendingStops().invokeOnCompletion { retryingLinks.value = false }
    }

    fun onRequestDelete(hike: HikeSummary) {
        pendingDeleteHikeState.value = hike
    }

    fun onCancelDelete() {
        pendingDeleteHikeState.value = null
    }

    internal val deletedHikes = HikeNavigationResults<HikeId>()

    fun onConfirmDelete() {
        val target = pendingDeleteHikeState.value ?: return
        pendingDeleteHikeState.value = null
        viewModelScope.launch {
            // Also when the list closes meanwhile: the walk along a hike that is gone ends with it.
            val result = withContext(NonCancellable) {
                hikeRepository.deleteHike(target.id).onSuccess { trailWalkController.onHikeDeleted(target.id) }
            }
            if (result.isSuccess) {
                routeHighlightState.clearIfHike(target.id)
                actionErrorState.value = null
                deletedHikes.publish(target.id)
            } else {
                actionErrorState.value = DELETE_ERROR_KEY
            }
        }
    }

    private sealed interface OrderAction {
        class Move(val orderedIds: List<HikeId>, val run: MoveRun) : OrderAction

        data class SelectSort(val sort: HikeListSort) : OrderAction
    }

    /**
     * Moves made one on top of another. [order] is the newest of them, saved or not, and null while
     * the list on screen is what the next one starts from. Each holds those before it, so when one
     * cannot be saved the rest are not either.
     */
    private class MoveRun(var order: List<HikeId>? = null) {
        var hasFailed = false
    }

    private class ArrangedLibrary(
        val hikes: List<HikeSummary>,
        val isCustomOrder: Boolean,
        val settings: UserSettings,
        val activity: ActivityProjection
    )

    private data class ActivityProjection(
        val recordingHikeId: HikeId?,
        val walkedHikeId: HikeId?,
        val walkedPhase: TrailWalkPhase?,
        val selectedHikeId: HikeId?
    ) {
        val activeHikeId: HikeId? get() = recordingHikeId ?: walkedHikeId
    }

    private data class ImportStatus(
        val isImporting: Boolean = false,
        val progress: GpxImportProgress? = null,
        val importError: GpxImportFailure? = null,
        val pickerFailures: Int = 0,
        val importReport: GpxImportReport? = null,
        val summary: GpxImportBatchSummary? = null,
        val trackChoice: GpxTrackChoiceState? = null
    )

    private data class PendingDelete(val hike: HikeSummary, val hasLink: Boolean)

    private data class TransientLibraryState(
        val importing: ImportStatus,
        val actionError: String?,
        val pendingDelete: PendingDelete?,
        val linkRemoval: HikeLibraryUiState.LinkRemoval,
        val isReordering: Boolean
    )

    companion object {
        const val DELETE_ERROR_KEY = "delete_failed"
        const val SORT_ERROR_KEY = "sort_failed"
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

private const val BATCH_IN_FLIGHT_KEY = "library_gpx_batch_in_flight"
