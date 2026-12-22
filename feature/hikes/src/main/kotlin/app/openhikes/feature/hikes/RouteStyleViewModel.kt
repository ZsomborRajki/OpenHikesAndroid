package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.ui.navigation.RouteStyleRoute
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Immutable
data class RouteStyleUiState(
    val hikeId: HikeId,
    val title: String = "",
    val tintHex: String = RouteTint.DEFAULT_HEX,
    val borderHex: String = RouteBorder.NONE_HEX,
    val widthDp: Double = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
    val linePattern: RouteLinePattern = RouteLinePattern.Default,
    val routeColoring: RouteColoring = RouteColoring.Default,
    /**
     * The appearance of the map the line is drawn on, which decides the border of a line nobody
     * picked one for and the ground the swatches stand on.
     */
    val mapChrome: MapChrome = MapChrome.LIGHT,
    val isLoaded: Boolean = false,
    val hasSaveError: Boolean = false,
    /** How many changes made here have failed to save: tells the same error twice apart. */
    val saveFailureCount: Int = 0
)

/**
 * Coordinates live route tint, border, line width, pattern, and shared route-coloring editing for
 * [RouteStyleRoute].
 */
@HiltViewModel(assistedFactory = RouteStyleViewModel.Factory::class)
class RouteStyleViewModel @AssistedInject constructor(
    @Assisted rawHikeId: String,
    private val hikeRepository: HikeRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val mapClaimCoordinator: MapClaimCoordinator
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(rawHikeId: String): RouteStyleViewModel
    }

    val hikeId: HikeId = HikeId(rawHikeId)
    private val routeKey = RouteStyleRoute(hikeId)
    private val saveErrorState = MutableStateFlow(SaveErrorState())
    private val styleEditState = MutableStateFlow(StyleEditState())
    private val observedStyle = AtomicReference<RouteStyleUpdate?>(null)
    private val styleMutex = Mutex()

    private val sharedSettingsFlow = userSettingsRepository.userSettings
        .catch { exception ->
            if (exception is IOException) {
                emit(UserSettings())
            } else {
                throw exception
            }
        }
        .map { settings ->
            SharedStyleSettings(
                routeColoring = settings.routeColoring,
                mapChrome = MapStyleCatalog.style(settings.mapStyleId).chrome
            )
        }
        .distinctUntilChanged()

    val uiState: StateFlow<RouteStyleUiState> = combine(
        hikeRepository.observeHike(hikeId).onEach { hike ->
            val observed = hike?.toStyleUpdate()
            observedStyle.set(observed)
            if (observed != null) {
                styleEditState.update { current ->
                    if (current.queuedStyle == null && current.lastSavedStyle == observed) {
                        current.copy(lastSavedStyle = null)
                    } else {
                        current
                    }
                }
            }
        },
        styleEditState,
        sharedSettingsFlow,
        saveErrorState
    ) { hike, edits, shared, saveError ->
        if (hike == null) {
            RouteStyleUiState(
                hikeId = hikeId,
                routeColoring = shared.routeColoring,
                mapChrome = shared.mapChrome,
                isLoaded = true,
                hasSaveError = saveError.isShown,
                saveFailureCount = saveError.failureCount
            )
        } else {
            val active = edits.queuedStyle ?: edits.lastSavedStyle ?: hike.toStyleUpdate()
            RouteStyleUiState(
                hikeId = hikeId,
                title = hike.displayTitle,
                tintHex = active.tintHex,
                borderHex = active.routeBorderHex,
                widthDp = active.clampedWidthDp,
                linePattern = active.linePattern,
                routeColoring = shared.routeColoring,
                mapChrome = shared.mapChrome,
                isLoaded = true,
                hasSaveError = saveError.isShown,
                saveFailureCount = saveError.failureCount
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = RouteStyleUiState(hikeId = hikeId)
    )

    init {
        mapClaimCoordinator.registerClaim(
            MapClaim(
                routeKey = routeKey,
                depth = INITIAL_CLAIM_DEPTH,
                selectedHikeId = hikeId
            )
        )
    }

    override fun onCleared() {
        mapClaimCoordinator.releaseClaim(routeKey)
    }

    fun onTintSelected(tintHex: String) {
        persistStyle { current -> current.copy(tintHex = tintHex) }
    }

    fun onBorderSelected(borderHex: String) {
        persistStyle { current -> current.copy(routeBorderHex = borderHex) }
    }

    fun onWidthChanged(widthDp: Double) {
        persistStyle { current -> current.copy(routeWidthDp = widthDp) }
    }

    fun onPatternSelected(pattern: RouteLinePattern) {
        persistStyle { current -> current.copy(linePattern = pattern) }
    }

    fun onRouteColoringSelected(coloring: RouteColoring) {
        viewModelScope.launch {
            try {
                userSettingsRepository.setRouteColoring(coloring)
                clearSaveError()
            } catch (_: IOException) {
                showSaveError()
            }
        }
    }

    fun onDismissError() {
        clearSaveError()
    }

    private fun showSaveError() {
        saveErrorState.update { SaveErrorState(isShown = true, failureCount = it.failureCount + 1) }
    }

    private fun clearSaveError() {
        saveErrorState.update { it.copy(isShown = false) }
    }

    private fun persistStyle(transform: (RouteStyleUpdate) -> RouteStyleUpdate) {
        val state = uiState.value
        styleEditState.update { current ->
            val base = current.queuedStyle
                ?: current.lastSavedStyle
                ?: observedStyle.get()
                ?: RouteStyleUpdate(
                    tintHex = state.tintHex,
                    routeBorderHex = state.borderHex,
                    routeWidthDp = state.widthDp,
                    linePattern = state.linePattern
                ).normalized()
            current.copy(
                queuedStyle = transform(base).normalized(),
                queuedRevision = current.queuedRevision + 1L
            )
        }
        viewModelScope.launch {
            flushQueuedEdits()
        }
    }

    private suspend fun flushQueuedEdits() {
        styleMutex.withLock {
            while (true) {
                val snapshot = styleEditState.value
                val target = snapshot.queuedStyle ?: return@withLock
                val targetRevision = snapshot.queuedRevision
                val result = hikeRepository.updateRouteStyle(hikeId, target)
                if (result.isFailure) showSaveError() else clearSaveError()
                val shouldContinue = if (result.isSuccess) {
                    applyWriteSuccess(target, targetRevision)
                } else {
                    applyWriteFailure(targetRevision)
                }
                if (!shouldContinue) return@withLock
            }
        }
    }

    private fun applyWriteSuccess(savedStyle: RouteStyleUpdate, targetRevision: Long): Boolean {
        var hasMoreWork = false
        styleEditState.update { current ->
            if (current.queuedRevision == targetRevision) {
                hasMoreWork = false
                current.copy(
                    queuedStyle = null,
                    lastSavedStyle = if (observedStyle.get() == savedStyle) null else savedStyle
                )
            } else {
                hasMoreWork = true
                current.copy(lastSavedStyle = savedStyle)
            }
        }
        return hasMoreWork
    }

    private fun applyWriteFailure(targetRevision: Long): Boolean {
        var hasMoreWork = false
        styleEditState.update { current ->
            if (current.queuedRevision == targetRevision) {
                hasMoreWork = false
                current.copy(queuedStyle = null)
            } else {
                hasMoreWork = true
                current
            }
        }
        return hasMoreWork
    }

    /** What this screen shows from the settings every hike shares. */
    private data class SharedStyleSettings(val routeColoring: RouteColoring, val mapChrome: MapChrome)

    private data class SaveErrorState(val isShown: Boolean = false, val failureCount: Int = 0)

    private data class StyleEditState(
        val queuedStyle: RouteStyleUpdate? = null,
        val lastSavedStyle: RouteStyleUpdate? = null,
        val queuedRevision: Long = 0L
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val INITIAL_CLAIM_DEPTH = 2
    }
}

private fun RouteStyleUpdate.normalized(): RouteStyleUpdate = copy(routeWidthDp = clampedWidthDp)

private fun Hike.toStyleUpdate(): RouteStyleUpdate = RouteStyleUpdate(
    tintHex = tintHex,
    routeBorderHex = routeBorderHex,
    routeWidthDp = routeWidthDp,
    linePattern = linePattern
).normalized()
