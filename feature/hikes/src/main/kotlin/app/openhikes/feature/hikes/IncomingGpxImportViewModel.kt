package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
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
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/**
 * An imported hike waiting to be opened; [token] tells one import's request from the next.
 */
@Immutable
data class ImportedHikeToOpen(val token: Long, val hikeId: HikeId)

/**
 * What one imported file left out that nothing had said before; [token] tells one file's report
 * from the next, so dismissing it never takes down a later one unread.
 */
@Immutable
data class IncomingImportReport(val token: Long, val report: GpxImportReport)

/**
 * Outcome of the latest GPX file another app handed OpenHikes. [pendingReports] holds one report
 * per file that left something out, in arrival order, until each is dismissed; [importReport] is
 * the one on screen.
 */
@Immutable
data class IncomingGpxImportUiState(
    val hikeToOpen: ImportedHikeToOpen? = null,
    val failure: GpxImportFailure? = null,
    val trackChoice: GpxTrackChoiceState? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val pendingReports: List<IncomingImportReport> = emptyList()
) {
    val importReport: IncomingImportReport?
        get() = pendingReports.firstOrNull()
}

/**
 * Imports GPX files other apps hand OpenHikes, opened from Files or an attachment or shared to it,
 * through the same bounded [HikeRepository.importGpxUri] the library's picker uses: one hike per
 * track the hiker keeps, with the same track choice for a file holding several and the same
 * failure reasons.
 *
 * It belongs to the activity rather than to a screen, so an import finishes and its outcome is
 * shown whatever screen is up, and survives a configuration change. Files are imported one at a
 * time in the order they arrive, so a second file handed over mid-import is never dropped.
 *
 * A file kept without everything it marked opens its hike all the same and says what was left out
 * ([GpxImportReport]) until the hiker dismisses it: held as state rather than sent as an event, so
 * a rotation or a screen change neither loses it nor shows it twice, and kept in [savedState], so
 * one the system ended the app under comes back when the hiker returns rather than being lost.
 */
@HiltViewModel
class IncomingGpxImportViewModel @Inject constructor(
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val savedState: SavedStateHandle
) : ViewModel() {
    private val state = MutableStateFlow(
        IncomingGpxImportUiState(pendingReports = decodeReports(savedState.get<LongArray>(PENDING_REPORTS_KEY)))
    )
    private val trackChoice = GpxTrackChoiceHolder()
    private val pendingFiles = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)
    private var nextToken = state.value.pendingReports.maxOfOrNull { it.token } ?: 0L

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
                val opened = ImportedHikeToOpen(nextToken, first.id)
                val report = GpxImportReport.of(result)
                    ?.takeIf { it.leavesSomethingOut }
                    ?.let { IncomingImportReport(nextToken, it) }
                state.update { it.copy(hikeToOpen = opened) }
                if (report != null) updateReports { it + report }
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

    fun onDismissImportReport(token: Long) {
        updateReports { reports -> reports.filterNot { it.token == token } }
    }

    private fun updateReports(transform: (List<IncomingImportReport>) -> List<IncomingImportReport>) {
        val updated = state.updateAndGet { it.copy(pendingReports = transform(it.pendingReports)) }
        savedState[PENDING_REPORTS_KEY] = encodeReports(updated.pendingReports)
    }
}

private const val STOP_TIMEOUT_MILLIS = 5_000L
private const val PENDING_REPORTS_KEY = "incoming_gpx_pending_reports"
private const val FIELDS_PER_REPORT = 6

/** The reports as one flat array a saved-state bundle holds: a token, then the report's counts. */
private fun encodeReports(reports: List<IncomingImportReport>): LongArray = reports.flatMap { (token, report) ->
    listOf(
        token,
        report.importedCount.toLong(),
        report.offeredTrackCount.toLong(),
        report.placesPastLimit.toLong(),
        report.photoMarkersPastLimit.toLong(),
        report.photosLeftOut.toLong()
    )
}.toLongArray()

private fun decodeReports(saved: LongArray?): List<IncomingImportReport> {
    if (saved == null || saved.size % FIELDS_PER_REPORT != 0) return emptyList()
    return saved.toList().chunked(FIELDS_PER_REPORT).map { fields ->
        IncomingImportReport(
            token = fields[0],
            report = GpxImportReport(
                importedCount = fields[1].toInt(),
                offeredTrackCount = fields[2].toInt(),
                placesPastLimit = fields[3].toInt(),
                photoMarkersPastLimit = fields[4].toInt(),
                photosLeftOut = fields[5].toInt()
            )
        )
    }
}
