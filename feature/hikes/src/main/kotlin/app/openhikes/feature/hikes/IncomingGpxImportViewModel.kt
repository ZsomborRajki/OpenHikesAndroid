package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * An imported hike waiting to be opened; [token] tells one import's request from the next.
 */
@Immutable
data class ImportedHikeToOpen(val token: Long, val hikeId: HikeId)

/**
 * Outcome of the latest GPX file another app handed OpenHikes.
 */
@Immutable
data class IncomingGpxImportUiState(
    val hikeToOpen: ImportedHikeToOpen? = null,
    val failure: GpxImportFailure? = null,
    val trackChoice: GpxTrackChoiceState? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC
)

/**
 * Imports GPX files other apps hand OpenHikes, opened from Files or an attachment or shared to it,
 * through the same bounded [HikeRepository.importGpxUri] the library's picker uses: one hike per
 * track the hiker keeps, with the same track choice for a file holding several and the same
 * failure reasons.
 *
 * It belongs to the activity rather than to a screen, so an import finishes and its outcome is
 * shown whatever screen is up, and survives a configuration change. Files are imported one at a
 * time in the order they arrive, so a second file handed over mid-import is never dropped.
 */
@HiltViewModel
class IncomingGpxImportViewModel @Inject constructor(
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository
) : ViewModel() {
    private val state = MutableStateFlow(IncomingGpxImportUiState())
    private val trackChoice = GpxTrackChoiceHolder()
    private val pendingFiles = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)
    private var nextToken = 0L

    val uiState: StateFlow<IncomingGpxImportUiState> = combine(
        state,
        trackChoice.state,
        userSettingsRepository.userSettings.map { it.distanceUnit }.catch { emit(DistanceUnit.METRIC) }
    ) { current, choice, distanceUnit ->
        current.copy(trackChoice = choice, distanceUnit = distanceUnit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), IncomingGpxImportUiState())

    init {
        viewModelScope.launch {
            for ((uriString, requireGpxFileName) in pendingFiles) {
                importFile(uriString, requireGpxFileName)
            }
        }
    }

    /**
     * Queues the file at [uriString]. [requireGpxFileName] is set for a file handed over with a
     * generic type, which is imported only if its display name ends in `.gpx`.
     */
    fun onIncomingGpx(uriString: String, requireGpxFileName: Boolean = false) {
        pendingFiles.trySend(uriString to requireGpxFileName)
    }

    private suspend fun importFile(uriString: String, requireGpxFileName: Boolean) {
        when (val result = hikeRepository.importIncomingGpxUri(uriString, requireGpxFileName, trackChoice)) {
            is GpxImportResult.Success -> {
                val first = result.importedHikes.firstOrNull() ?: return
                nextToken += 1
                state.update { it.copy(hikeToOpen = ImportedHikeToOpen(nextToken, first.id)) }
            }
            is GpxImportResult.Failure -> state.update { it.copy(failure = result.reason) }
        }
    }

    fun onHikeOpened(token: Long) {
        state.update { current ->
            if (current.hikeToOpen?.token == token) current.copy(hikeToOpen = null) else current
        }
    }

    fun onToggleTrack(index: Int) {
        trackChoice.toggle(index)
    }

    fun onConfirmTrackChoice() {
        trackChoice.confirm()
    }

    fun onCancelTrackChoice() {
        trackChoice.cancel()
    }

    fun onDismissFailure() {
        state.update { it.copy(failure = null) }
    }
}

private const val STOP_TIMEOUT_MILLIS = 5_000L
