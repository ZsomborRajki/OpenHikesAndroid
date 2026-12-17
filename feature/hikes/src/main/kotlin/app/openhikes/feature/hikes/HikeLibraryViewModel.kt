package app.openhikes.feature.hikes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.common.DefaultDispatcher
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
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Coordinates the hike library list, sorting, custom reordering, background Hilliest elevation
 * validation, GPX import flow (asking which tracks of a multi-track file to keep, then reporting
 * what was imported and left out), and delete confirmation state.
 *
 * A picked file's hikes are handed to [GpxImportLandings], which opens the first on the map as long
 * as the hiker chose nothing else while the file was read: the moment they picked it is claimed
 * from [MapFocusGate] when the picker answers, so the trip to the picker and back is not a move.
 */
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
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
) : ViewModel() {
    private val isImportingState = MutableStateFlow(false)
    private val importErrorState = MutableStateFlow<GpxImportFailure?>(null)
    private val importReportState = MutableStateFlow<GpxImportReport?>(null)
    private val trackChoice = GpxTrackChoiceHolder()
    private val actionErrorState = MutableStateFlow<String?>(null)
    private val pendingDeleteHikeState = MutableStateFlow<HikeSummary?>(null)
    private val isReorderingState = MutableStateFlow(false)
    private val orderActions = Channel<OrderAction>(Channel.UNLIMITED)

    private val settingsFlow = userSettingsRepository.userSettings.catch { exception ->
        if (exception is IOException) {
            emit(UserSettings())
        } else {
            throw exception
        }
    }

    private val importState = combine(
        isImportingState,
        importErrorState,
        importReportState,
        trackChoice.state
    ) { isImporting, importError, importReport, choice ->
        ImportProjection(
            isImporting = isImporting,
            importError = importError,
            importReport = importReport,
            trackChoice = choice
        )
    }

    private val dialogAndModeState = combine(
        importState,
        actionErrorState,
        pendingDeleteHikeState,
        isReorderingState
    ) { importing, actionError, pendingDelete, isReordering ->
        TransientLibraryState(
            importing = importing,
            actionError = actionError,
            pendingDeleteHike = pendingDelete,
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

    val uiState: StateFlow<HikeLibraryUiState> = combine(
        hikeRepository.hikes,
        settingsFlow,
        activityState,
        dialogAndModeState
    ) { rawHikes, settings, activity, transient ->
        val activeHikeId = activity.recordingHikeId ?: activity.walkedHikeId
        val isCustomOrder = HikeListOrder.isCustom(rawHikes)
        val arranged = HikeListOrder.arrange(
            hikes = rawHikes,
            activeHikeId = activeHikeId,
            sort = settings.hikeListSort
        )
        val effectiveReordering = transient.isReordering && movableHikeCount(arranged, activeHikeId) > 1
        HikeLibraryUiState(
            hikes = arranged,
            distanceUnit = settings.distanceUnit,
            sort = settings.hikeListSort,
            isCustomOrder = isCustomOrder,
            isReordering = effectiveReordering,
            activeHikeId = activeHikeId,
            recordingHikeId = activity.recordingHikeId,
            selectedHikeId = activity.selectedHikeId,
            walkedHikeId = activity.walkedHikeId,
            walkedPhase = activity.walkedPhase,
            isImporting = transient.importing.isImporting,
            importError = transient.importing.importError,
            importReport = transient.importing.importReport,
            trackChoice = transient.importing.trackChoice,
            actionError = transient.actionError,
            pendingDeleteHike = transient.pendingDeleteHike
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = HikeLibraryUiState()
    )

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
            var hasSavedCustomOrder = false
            for (action in orderActions) {
                when (action) {
                    is OrderAction.Move -> {
                        val result = hikeRepository.saveCustomHikeOrder(action.orderedIds)
                        if (result.isSuccess) {
                            hasSavedCustomOrder = true
                            actionErrorState.value = null
                        } else {
                            actionErrorState.value = SORT_ERROR_KEY
                        }
                    }
                    is OrderAction.SelectSort -> {
                        hasSavedCustomOrder = applyBuiltInSort(action.sort, hasSavedCustomOrder)
                    }
                }
            }
        }
    }

    private suspend fun applyBuiltInSort(sort: HikeListSort, hasSavedCustomOrder: Boolean): Boolean {
        val needsClear = hasSavedCustomOrder || HikeListOrder.isCustom(hikeRepository.hikes.first())
        if (needsClear) {
            val clearResult = hikeRepository.clearCustomHikeOrder()
            if (clearResult.isFailure) {
                actionErrorState.value = SORT_ERROR_KEY
                return hasSavedCustomOrder
            }
        }
        return try {
            userSettingsRepository.setHikeListSort(sort)
            actionErrorState.value = null
            false
        } catch (_: IOException) {
            actionErrorState.value = SORT_ERROR_KEY
            false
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

    fun onSelectSort(sort: HikeListSort) {
        isReorderingState.value = false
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

    fun onMoveHike(fromIndex: Int, toIndex: Int) {
        val current = uiState.value
        val nextIds = HikeListOrder.move(
            displayed = current.hikes,
            fromIndex = fromIndex,
            toIndex = toIndex,
            activeHikeId = current.activeHikeId
        ) ?: return
        orderActions.trySend(OrderAction.Move(nextIds))
    }

    fun onImportGpxUri(uriString: String) {
        if (isImportingState.value) return
        val focus = mapFocusGate.claim(
            activityUnderWay(recordingController.state.value, trailWalkController.sessionState.value)
        )
        viewModelScope.launch {
            isImportingState.value = true
            importErrorState.value = null
            importReportState.value = null
            when (val result = hikeRepository.importGpxUri(uriString, trackChoice)) {
                is GpxImportResult.Success -> {
                    importReportState.value = GpxImportReport.of(result)
                    if (result.importedHikes.isNotEmpty()) {
                        importLandings.land(GpxImportLanding(focus, result.importedHikes))
                    }
                }
                is GpxImportResult.Failure -> importErrorState.value = result.reason
            }
            isImportingState.value = false
        }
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
        importErrorState.value = null
    }

    fun onDismissImportReport() {
        importReportState.value = null
    }

    fun onDismissActionError() {
        actionErrorState.value = null
    }

    fun onRequestDelete(hike: HikeSummary) {
        pendingDeleteHikeState.value = hike
    }

    fun onCancelDelete() {
        pendingDeleteHikeState.value = null
    }

    fun onConfirmDelete(onHikeDeleted: (HikeId) -> Unit) {
        val target = pendingDeleteHikeState.value ?: return
        pendingDeleteHikeState.value = null
        viewModelScope.launch {
            val result = hikeRepository.deleteHike(target.id)
            if (result.isSuccess) {
                trailWalkController.onHikeDeleted(target.id)
                routeHighlightState.clearIfHike(target.id)
                actionErrorState.value = null
                onHikeDeleted(target.id)
            } else {
                actionErrorState.value = DELETE_ERROR_KEY
            }
        }
    }

    private sealed interface OrderAction {
        data class Move(val orderedIds: List<HikeId>) : OrderAction

        data class SelectSort(val sort: HikeListSort) : OrderAction
    }

    private data class ActivityProjection(
        val recordingHikeId: HikeId?,
        val walkedHikeId: HikeId?,
        val walkedPhase: TrailWalkPhase?,
        val selectedHikeId: HikeId?
    )

    private data class ImportProjection(
        val isImporting: Boolean,
        val importError: GpxImportFailure?,
        val importReport: GpxImportReport?,
        val trackChoice: GpxTrackChoiceState?
    )

    private data class TransientLibraryState(
        val importing: ImportProjection,
        val actionError: String?,
        val pendingDeleteHike: HikeSummary?,
        val isReordering: Boolean
    )

    companion object {
        const val DELETE_ERROR_KEY = "delete_failed"
        const val SORT_ERROR_KEY = "sort_failed"
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
