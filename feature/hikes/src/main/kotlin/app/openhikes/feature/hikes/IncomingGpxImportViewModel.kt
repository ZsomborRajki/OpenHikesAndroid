package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.MapFocusToken
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LeftOutPhotos
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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
 * Why one file handed over on its own became no hike; [token] tells one file's failure from the
 * next, so dismissing it never takes down a later one unread. [fileName] is the name its provider
 * gives it, `null` when it gives none.
 */
@Serializable
@Immutable
data class IncomingImportFailure(val token: Long, val reason: GpxImportFailure, val fileName: String?)

/**
 * What several files shared together became, said once for all of them; [token] tells one share's
 * summary from the next.
 */
@Immutable
data class IncomingImportSummary(val token: Long, val summary: GpxImportBatchSummary)

/**
 * Which file of how many is being read; [token] tells one file's or share's notice from the next,
 * so a Stop meant for one never stops the next, whose notice may take its place on screen.
 */
@Immutable
data class IncomingImportProgress(val token: Long, val progress: GpxImportProgress)

/**
 * An imported hike that didn't take the map, because the hiker chose something else while its file
 * was being read: said in a notice with an Open action rather than pulled over what they chose.
 * [hikeCount] counts every hike the file became, and those of earlier files whose notice was still
 * up; [hikeId] and [title] are the first of the newest file's.
 */
@Immutable
data class ImportedHikeNotice(val token: Long, val hikeId: HikeId, val title: String, val hikeCount: Int)

/**
 * Outcome of the latest GPX file another app handed OpenHikes, or the library imported. [hikeToOpen]
 * is a hike allowed to take the map; [landedNotice] one that wasn't. [pendingFailures] holds one
 * failure per file that became no hike, and [pendingReports] one report per file that left
 * something out, in arrival order, until each is dismissed; [failure] and [importReport] are the
 * ones on screen, a failure first. [pendingSummaries] holds one summary per share of several files
 * that failed or left something out, shown after any failure and report. [importProgress] is there
 * while several files are read, and once a single one has kept the hiker waiting.
 */
@Immutable
data class IncomingGpxImportUiState(
    val hikeToOpen: ImportedHikeToOpen? = null,
    val landedNotice: ImportedHikeNotice? = null,
    val pendingFailures: List<IncomingImportFailure> = emptyList(),
    val trackChoice: GpxTrackChoiceState? = null,
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    val pendingReports: List<IncomingImportReport> = emptyList(),
    val pendingSummaries: List<IncomingImportSummary> = emptyList(),
    val importProgress: IncomingImportProgress? = null
) {
    val failure: IncomingImportFailure?
        get() = pendingFailures.firstOrNull()

    val importReport: IncomingImportReport?
        get() = pendingReports.firstOrNull()

    val importSummary: IncomingImportSummary?
        get() = pendingSummaries.firstOrNull()
}

/**
 * Imports GPX files other apps hand OpenHikes, opened from Files or an attachment or shared to it,
 * through the same bounded [HikeRepository.importGpxUri] the library's picker uses: one hike per
 * track the hiker keeps, with the same track choice for a file holding several and the same
 * failure reasons.
 *
 * It belongs to the activity rather than to a screen, so an import finishes and its outcome is
 * shown whatever screen is up, and survives a configuration change. Files are imported one at a
 * time in the order they arrive, so a second file handed over mid-import is never dropped. Several
 * files shared at once are one [GpxImportBatch]: one choice of the hiker's, one landing, and one
 * [GpxImportBatchSummary] for every file that failed or left something out, rather than a dialog
 * per file. Either way the hiker sees that a slow file is being read and can stop it
 * ([onStopImport]), which starts the next one at once even if the provider never answers.
 *
 * It also decides where every finished import lands, its own and those the library hands over
 * through [GpxImportLandings]. The first hike a file became takes the map only if [MapFocusGate]
 * says nothing newer happened since the hiker asked for the file, and the same recording or walk,
 * or none, is under way, checked when the import ends and again when the hike is about to open.
 * Otherwise the hiker chose something else meanwhile (another hike, Search, Trail Maker, a
 * recording, a second file, Back), and what they chose stays: the hike is kept and said in
 * [IncomingGpxImportUiState.landedNotice], with an Open action, instead. The notice is kept in
 * [savedState], and so is a hike still waiting to open, as a notice, because a gate taken before
 * the system ended the app can't vouch for the screen after it.
 *
 * A file that became no hike says why ([IncomingImportFailure]), and one kept without everything it
 * marked says what was left out ([GpxImportReport]), each file in turn until the hiker dismisses
 * it, wherever its hike landed. Both are held as state rather than sent as events, so a rotation or
 * a screen change neither loses one nor shows it twice, and kept in [savedState], so one the system
 * ended the app under comes back when the hiker returns rather than being lost.
 */
@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions")
class IncomingGpxImportViewModel @Inject constructor(
    private val hikeRepository: HikeRepository,
    userSettingsRepository: UserSettingsRepository,
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val mapFocusGate: MapFocusGate,
    landings: GpxImportLandings,
    private val savedState: SavedStateHandle
) : ViewModel() {
    private val state = MutableStateFlow(
        IncomingGpxImportUiState(
            pendingFailures = decodeFailures(savedState.get<String>(PENDING_FAILURES_KEY)),
            pendingReports = decodeReports(
                saved = savedState.get<LongArray>(PENDING_REPORTS_KEY),
                unopenedPhotos = savedState.get<String>(PENDING_UNOPENED_PHOTOS_KEY),
                tooLargePhotos = savedState.get<String>(PENDING_TOO_LARGE_PHOTOS_KEY)
            ),
            pendingSummaries = decodeSummaries(savedState.get<String>(PENDING_SUMMARIES_KEY)),
            landedNotice = decodeNotice(savedState.get<Array<String>>(LANDED_NOTICE_KEY))
        )
    )
    private val trackChoice = GpxTrackChoiceHolder()
    private val pendingFiles = Channel<IncomingFiles>(Channel.UNLIMITED)
    private var runningBatch: GpxImportBatch? = null
    private var nextToken = maxOf(
        state.value.pendingFailures.maxOfOrNull { it.token } ?: 0L,
        state.value.pendingReports.maxOfOrNull { it.token } ?: 0L,
        state.value.pendingSummaries.maxOfOrNull { it.token } ?: 0L,
        state.value.landedNotice?.token ?: 0L
    )

    init {
        // A share the system ended the app in the middle of is not resumed, but said: what it
        // kept, and how many files it never got to.
        decodeBatchSummary(savedState.get<String>(BATCH_IN_FLIGHT_KEY))?.let { interrupted ->
            savedState.remove<String>(BATCH_IN_FLIGHT_KEY)
            nextToken += 1
            updateSummaries { it + IncomingImportSummary(nextToken, interrupted) }
        }
    }

    /** The hike in [IncomingGpxImportUiState.hikeToOpen], and when its file was asked for. */
    private var waitingToOpen: Pair<MapFocusToken, ImportedHikeNotice>? = null

    val uiState: StateFlow<IncomingGpxImportUiState> = combine(
        state,
        trackChoice.state,
        userSettingsRepository.userSettings.map { it.distanceUnit }.catch { emit(DistanceUnit.METRIC) }
    ) { current, choice, distanceUnit ->
        current.copy(trackChoice = choice, distanceUnit = distanceUnit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), IncomingGpxImportUiState())

    init {
        viewModelScope.launch {
            for (files in pendingFiles) {
                if (files.uriStrings.size == 1) importFile(files) else importFiles(files)
            }
        }
        viewModelScope.launch {
            for (landing in landings.landings) {
                land(landing)
            }
        }
    }

    /**
     * Queues the file at [uriString]. [requireGpxFileName] is set for a file handed over with a
     * generic type, which is imported only if its display name ends in `.gpx`. Handing a file over
     * is the hiker's newest choice, so it outranks any import still running.
     */
    fun onIncomingGpx(uriString: String, requireGpxFileName: Boolean = false) {
        val needingGpxFileName = if (requireGpxFileName) setOf(uriString) else emptySet()
        pendingFiles.trySend(IncomingFiles(listOf(uriString), mapFocusGate.claim(underWay()), needingGpxFileName))
    }

    /**
     * Queues several files shared together ([android.content.Intent.ACTION_SEND_MULTIPLE]) as one
     * batch: one newer choice of the hiker's, landing once, with one summary, its progress in
     * [IncomingGpxImportUiState.importProgress] and a Stop ([onStopImport]). A share whose type is
     * not a GPX type can mix in other files: those in [needingGpxFileName] are imported only if
     * their display name ends in `.gpx`, and are otherwise named among the files that failed.
     */
    fun onIncomingGpxFiles(uriStrings: List<String>, needingGpxFileName: Set<String> = emptySet()) {
        val distinct = uriStrings.distinct()
        when {
            distinct.size == 1 -> onIncomingGpx(distinct.single(), distinct.single() in needingGpxFileName)
            distinct.size > 1 -> pendingFiles.trySend(
                IncomingFiles(distinct, mapFocusGate.claim(underWay()), needingGpxFileName)
            )
        }
    }

    /**
     * Stops the file or the share whose notice carries [token], keeping the files already imported,
     * and lets the next one waiting start at once. A second tap as the notice goes stops nothing:
     * the file or share after it has a token of its own.
     */
    fun onStopImport(token: Long) {
        if (state.value.importProgress?.token == token) runningBatch?.stop()
    }

    private suspend fun importFiles(files: IncomingFiles) {
        val batch = GpxImportBatch(files.uriStrings)
        nextToken += 1
        val token = nextToken
        savedState[BATCH_IN_FLIGHT_KEY] = encodeBatchSummary(batch.summaryBeforeStart())
        val outcome = runBatch(
            batch = batch,
            files = files,
            onFileStarted = { progress ->
                state.update { it.copy(importProgress = IncomingImportProgress(token, progress)) }
            },
            onFileDone = { soFar -> savedState[BATCH_IN_FLIGHT_KEY] = encodeBatchSummary(soFar) }
        )
        savedState.remove<String>(BATCH_IN_FLIGHT_KEY)
        val hikes = outcome.landingHikes
        if (hikes.isNotEmpty()) land(GpxImportLanding(files.focus, hikes))
        if (outcome.summary.leavesSomethingOut) {
            nextToken += 1
            updateSummaries { it + IncomingImportSummary(nextToken, outcome.summary) }
        }
    }

    private suspend fun importFile(files: IncomingFiles) {
        nextToken += 1
        val token = nextToken
        val outcome = coroutineScope {
            val notice = launch { showProgressOnceSlow(token) }
            runBatch(GpxImportBatch(files.uriStrings), files).also { notice.cancel() }
        }
        // No result once stopped before the file was kept: the hiker knows, so nothing is said.
        outcome.results.singleOrNull()?.let { landOrExplain(it, files.focus) }
    }

    private fun landOrExplain(file: GpxImportFileResult, focus: MapFocusToken) {
        when (val result = file.result) {
            is GpxImportResult.Success -> {
                if (result.importedHikes.isEmpty()) return
                land(GpxImportLanding(focus, result.importedHikes))
                val report = GpxImportReport.of(result)?.takeIf { it.leavesSomethingOut } ?: return
                nextToken += 1
                updateReports { it + IncomingImportReport(nextToken, report) }
            }
            is GpxImportResult.Failure -> {
                nextToken += 1
                updateFailures { it + IncomingImportFailure(nextToken, result.reason, file.fileName) }
            }
        }
    }

    /**
     * Shows the notice of a single file once reading it has taken [SLOW_FILE_MILLIS], so a file
     * that is quickly read never flashes it. While its track choice is up the hiker is not waiting
     * for the file but the file for them, so the notice is down and the time starts over after it.
     */
    private suspend fun showProgressOnceSlow(token: Long) {
        trackChoice.state.map { it != null }.distinctUntilChanged().collectLatest { isAsking ->
            state.update { it.copy(importProgress = null) }
            if (!isAsking) {
                delay(SLOW_FILE_MILLIS)
                val progress = IncomingImportProgress(token, GpxImportProgress(position = 1, total = 1))
                state.update { it.copy(importProgress = progress) }
            }
        }
    }

    /** Runs [batch], which [onStopImport] can stop meanwhile, and takes its progress down after. */
    private suspend fun runBatch(
        batch: GpxImportBatch,
        files: IncomingFiles,
        onFileStarted: (GpxImportProgress) -> Unit = {},
        onFileDone: (GpxImportBatchSummary) -> Unit = {}
    ): GpxImportBatchOutcome {
        runningBatch = batch
        return try {
            batch.run(
                scope = viewModelScope,
                nameOf = hikeRepository::documentDisplayName,
                import = { uri ->
                    hikeRepository.importIncomingGpxUri(uri, uri in files.needingGpxFileName, trackChoice)
                },
                onFileStarted = onFileStarted,
                onFileDone = onFileDone
            )
        } finally {
            runningBatch = null
            state.update { it.copy(importProgress = null) }
        }
    }

    private fun land(landing: GpxImportLanding) {
        val first = landing.hikes.firstOrNull() ?: return
        nextToken += 1
        val notice = ImportedHikeNotice(nextToken, first.id, first.displayTitle, landing.hikes.size)
        if (mapFocusGate.holds(landing.focus, underWay())) {
            // A hike still waiting to open is older than this one, so it is said rather than lost.
            waitingToOpen?.let { (_, older) -> showNotice(older) }
            waitingToOpen = landing.focus to notice
            state.update { it.copy(hikeToOpen = ImportedHikeToOpen(notice.token, notice.hikeId)) }
            persistNotice()
        } else {
            showNotice(notice)
        }
    }

    /**
     * The hike for [token] is about to open: answers whether it still may take the map. If the
     * hiker chose something else since, it is said in a notice instead and this answers `false`.
     */
    fun onOpeningHike(token: Long): Boolean {
        val (focus, notice) = waitingToOpen?.takeIf { it.second.token == token } ?: return false
        waitingToOpen = null
        state.update { it.copy(hikeToOpen = null) }
        return if (mapFocusGate.holds(focus, underWay())) {
            persistNotice()
            true
        } else {
            showNotice(notice)
            false
        }
    }

    /** The notice went away unread, or the hiker opened its hike from it. */
    fun onDismissLandedNotice(token: Long) {
        if (state.value.landedNotice?.token != token) return
        state.update { it.copy(landedNotice = null) }
        persistNotice()
    }

    private fun underWay() = activityUnderWay(recordingController.state.value, trailWalkController.sessionState.value)

    /**
     * Says [notice], counting in the hikes of one still up, so a second file landing while the
     * hiker is busy never takes an unread notice down without a word.
     */
    private fun showNotice(notice: ImportedHikeNotice) {
        state.update { current ->
            val shown = current.landedNotice
            val counted = shown?.let { notice.copy(hikeCount = notice.hikeCount + it.hikeCount) } ?: notice
            current.copy(landedNotice = counted)
        }
        persistNotice()
    }

    private fun persistNotice() {
        val kept = state.value.landedNotice ?: waitingToOpen?.second
        savedState[LANDED_NOTICE_KEY] = kept?.let(::encodeNotice)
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

    fun onDismissFailure(token: Long) {
        updateFailures { failures -> failures.filterNot { it.token == token } }
    }

    fun onDismissImportReport(token: Long) {
        updateReports { reports -> reports.filterNot { it.token == token } }
    }

    fun onDismissImportSummary(token: Long) {
        updateSummaries { summaries -> summaries.filterNot { it.token == token } }
    }

    private fun updateFailures(transform: (List<IncomingImportFailure>) -> List<IncomingImportFailure>) {
        val updated = state.updateAndGet { it.copy(pendingFailures = transform(it.pendingFailures)) }
        savedState[PENDING_FAILURES_KEY] = Json.encodeToString(updated.pendingFailures)
    }

    private fun updateSummaries(transform: (List<IncomingImportSummary>) -> List<IncomingImportSummary>) {
        val updated = state.updateAndGet { it.copy(pendingSummaries = transform(it.pendingSummaries)) }
        savedState[PENDING_SUMMARIES_KEY] = encodeSummaries(updated.pendingSummaries)
    }

    private fun updateReports(transform: (List<IncomingImportReport>) -> List<IncomingImportReport>) {
        val updated = state.updateAndGet { it.copy(pendingReports = transform(it.pendingReports)) }
        savedState[PENDING_REPORTS_KEY] = encodeReports(updated.pendingReports)
        savedState[PENDING_UNOPENED_PHOTOS_KEY] = encodePhotos(updated.pendingReports) { it.unopenedPhotos }
        savedState[PENDING_TOO_LARGE_PHOTOS_KEY] = encodePhotos(updated.pendingReports) { it.tooLargePhotos }
    }

    private data class IncomingFiles(
        val uriStrings: List<String>,
        val focus: MapFocusToken,
        val needingGpxFileName: Set<String>
    )
}

private const val STOP_TIMEOUT_MILLIS = 5_000L

/**
 * How long a single file may take to read before the hiker is shown that it is being read: as long
 * as Android's own `ContentLoadingProgressBar` waits so that quick work never flashes one.
 */
internal const val SLOW_FILE_MILLIS = 500L
private const val PENDING_FAILURES_KEY = "incoming_gpx_pending_failures"
private const val PENDING_REPORTS_KEY = "incoming_gpx_pending_reports"
private const val PENDING_UNOPENED_PHOTOS_KEY = "incoming_gpx_pending_unopened_photos"
private const val PENDING_TOO_LARGE_PHOTOS_KEY = "incoming_gpx_pending_too_large_photos"
private const val LANDED_NOTICE_KEY = "incoming_gpx_landed_notice"
private const val PENDING_SUMMARIES_KEY = "incoming_gpx_pending_summaries"
private const val BATCH_IN_FLIGHT_KEY = "incoming_gpx_batch_in_flight"
private const val FIELDS_PER_REPORT = 6
private const val FIELDS_PER_NOTICE = 4

private fun decodeFailures(saved: String?): List<IncomingImportFailure> = saved
    ?.let { runCatching { Json.decodeFromString<List<IncomingImportFailure>>(it) }.getOrNull() }
    .orEmpty()

/**
 * The reports as one flat array a saved-state bundle holds: a token, then the report's counts. The
 * pictures Android could not open and those too large have names, so they go beside it
 * ([encodePhotos]), each under a key of its own.
 */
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

/** The [photos] of each report left out for one reason as one JSON string, by the report's token. */
private fun encodePhotos(reports: List<IncomingImportReport>, photos: (GpxImportReport) -> LeftOutPhotos): String =
    Json.encodeToString(reports.associate { it.token to photos(it.report) })

private fun decodePhotos(saved: String?): Map<Long, LeftOutPhotos> = saved
    ?.let { runCatching { Json.decodeFromString<Map<Long, LeftOutPhotos>>(it) }.getOrNull() }
    .orEmpty()

private fun decodeReports(
    saved: LongArray?,
    unopenedPhotos: String?,
    tooLargePhotos: String?
): List<IncomingImportReport> {
    if (saved == null || saved.size % FIELDS_PER_REPORT != 0) return emptyList()
    val unopened = decodePhotos(unopenedPhotos)
    val tooLarge = decodePhotos(tooLargePhotos)
    return saved.toList().chunked(FIELDS_PER_REPORT).map { fields ->
        IncomingImportReport(
            token = fields[0],
            report = GpxImportReport(
                importedCount = fields[1].toInt(),
                offeredTrackCount = fields[2].toInt(),
                placesPastLimit = fields[3].toInt(),
                photoMarkersPastLimit = fields[4].toInt(),
                photosLeftOut = fields[5].toInt(),
                unopenedPhotos = unopened[fields[0]] ?: LeftOutPhotos(),
                tooLargePhotos = tooLarge[fields[0]] ?: LeftOutPhotos()
            )
        )
    }
}

/** The notice as the strings a saved-state bundle holds: its token, hike, title and hike count. */
private fun encodeNotice(notice: ImportedHikeNotice): Array<String> =
    arrayOf(notice.token.toString(), notice.hikeId.value, notice.title, notice.hikeCount.toString())

private fun decodeNotice(saved: Array<String>?): ImportedHikeNotice? {
    val fields = saved?.takeIf { it.size == FIELDS_PER_NOTICE && it[1].isNotBlank() }
    val token = fields?.get(0)?.toLongOrNull()
    val hikeCount = fields?.get(3)?.toIntOrNull()
    return if (fields != null && token != null && hikeCount != null) {
        ImportedHikeNotice(token = token, hikeId = HikeId(fields[1]), title = fields[2], hikeCount = hikeCount)
    } else {
        null
    }
}

@Serializable
private data class SavedSummary(val token: Long, val summary: GpxImportBatchSummary)

/** The summaries as one JSON string a saved-state bundle holds, file names and all. */
private fun encodeSummaries(summaries: List<IncomingImportSummary>): String? = summaries
    .takeIf { it.isNotEmpty() }
    ?.let { list -> Json.encodeToString(list.map { SavedSummary(it.token, it.summary) }) }

private fun decodeSummaries(saved: String?): List<IncomingImportSummary> = saved
    ?.let { runCatching { Json.decodeFromString<List<SavedSummary>>(it) }.getOrNull() }
    .orEmpty()
    .map { IncomingImportSummary(it.token, it.summary) }
