package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import app.openhikes.core.common.BoundedText
import app.openhikes.core.data.GpxImportCommitGate
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.LeftOutPhotos
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The most files one trip to the picker, or one share, imports. Files are read one at a time and
 * each is held to the single-file limits, so this bounds how long a batch runs, not memory; the
 * files past it are said in the summary rather than read.
 */
internal const val MAX_FILES_PER_IMPORT = 100

/** Which file of how many a batch is reading, counted from 1. */
@Immutable
data class GpxImportProgress(val position: Int, val total: Int)

/**
 * One file of several that has something to say: why it became no hike ([failure]), or what its
 * one track left out past the caps. [position] counts from 1 in the order the files were picked,
 * and names the file when its provider gives no [fileName].
 */
@Serializable
@Immutable
data class GpxImportFileNote(
    val position: Int,
    val fileName: String?,
    val failure: GpxImportFailure? = null,
    val placesPastLimit: Int = 0,
    val photoMarkersPastLimit: Int = 0,
    val photosLeftOut: Int = 0,
    val unopenedPhotos: LeftOutPhotos = LeftOutPhotos(),
    val tooLargePhotos: LeftOutPhotos = LeftOutPhotos()
) {
    /** What the file left out, in the shape [leftOutSentences] reads. */
    val leftOut: GpxImportReport
        get() = GpxImportReport(
            importedCount = 0,
            offeredTrackCount = 0,
            placesPastLimit = placesPastLimit,
            photoMarkersPastLimit = photoMarkersPastLimit,
            photosLeftOut = photosLeftOut,
            unopenedPhotos = unopenedPhotos,
            tooLargePhotos = tooLargePhotos
        )
}

/**
 * What several files picked or shared together became, said once for all of them: how many hikes
 * they made, each file that failed or left something out ([notes], in file order), the files a
 * stop left unread ([stoppedCount]) and those past [MAX_FILES_PER_IMPORT] ([pastLimitCount]).
 *
 * A multi-track file the hiker chose no track of has nothing to say: they said so themselves.
 * Neither do the caps a multi-track file's choice already showed ([GpxImportReport.of]).
 */
@Serializable
@Immutable
data class GpxImportBatchSummary(
    val importedHikeCount: Int,
    val notes: List<GpxImportFileNote> = emptyList(),
    val stoppedCount: Int = 0,
    val pastLimitCount: Int = 0,
    val maxFiles: Int = MAX_FILES_PER_IMPORT
) {
    val failures: List<GpxImportFileNote>
        get() = notes.filter { it.failure != null }

    val leftOut: List<GpxImportFileNote>
        get() = notes.filter { it.failure == null }

    /** Whether some file was not imported, or not in full. */
    val leavesSomethingOut: Boolean
        get() = notes.isNotEmpty() || stoppedCount > 0 || pastLimitCount > 0
}

/**
 * One file a batch read to the end, under the name its provider gives it: asked for only when there
 * is something to say of the file, and `null` when it has none or is not said in time.
 */
internal data class GpxImportFileResult(val position: Int, val fileName: String?, val result: GpxImportResult)

/**
 * What a batch did: [results] for the files it read to the end, in order, and the [summary].
 *
 * [landingHikes] are every hike it kept, led by the one to show: the first hike of the last file
 * that kept one, as the iOS app leaves on the map after importing several files in turn.
 */
internal data class GpxImportBatchOutcome(val results: List<GpxImportFileResult>, val summary: GpxImportBatchSummary) {
    val landingHikes: List<HikeSummary>
        get() {
            val kept = results.flatMap { it.hikes }
            val lead = results.lastOrNull { it.hikes.isNotEmpty() }?.hikes?.first() ?: return kept
            return listOf(lead) + kept.filterNot { it.id == lead.id }
        }
}

private val GpxImportFileResult.hikes: List<HikeSummary>
    get() = (result as? GpxImportResult.Success)?.importedHikes.orEmpty()

/**
 * Imports the files of one pick or share, or the one file another app opened, one after another, so
 * only one file is ever held in memory, each through the single-file import with its limits and
 * track choice. A file that fails never stops the others, and the same document picked twice (or
 * named twice by one share) is read once. Files past [maxFiles] are left unread and counted.
 *
 * [stop] ends the batch at once, keeping every file already imported: the file being read is
 * abandoned, even a cloud file whose provider never answers, and the rest are left unread. Its
 * read is cancelled, so its hike is not kept once its provider answers. A file whose hikes had
 * begun to be written when Stop came ([GpxImportCommitGate]) is waited for and counted, so the
 * summary says what is really in the library.
 */
internal class GpxImportBatch(requested: List<String>, maxFiles: Int = MAX_FILES_PER_IMPORT) {
    private val distinct = requested.distinct()
    val files: List<String> = distinct.take(maxFiles)
    private val pastLimitCount = distinct.size - files.size
    private val maxFiles = maxFiles

    private var stopped = false
    private var waiting: CompletableDeferred<Pair<String?, GpxImportResult>?>? = null
    private var reading: Job? = null
    private var gate: GpxImportCommitGate? = null

    /** Whether this is one file, which says its outcome the way a lone import always has. */
    val isSingleFile: Boolean
        get() = distinct.size == 1

    /**
     * Reads every file in turn and returns what became of them. Each read runs in [scope] rather
     * than in the caller, so [stop] need not wait for a provider that never answers.
     * [onFileDone] hears the summary of the files done so far, the rest counted as stopped: what
     * to say if the system ends the app before the batch does.
     */
    suspend fun run(
        scope: CoroutineScope,
        nameOf: suspend (String) -> String?,
        import: suspend (String) -> GpxImportResult,
        onFileStarted: (GpxImportProgress) -> Unit = {},
        onFileDone: (GpxImportBatchSummary) -> Unit = {}
    ): GpxImportBatchOutcome {
        val results = mutableListOf<GpxImportFileResult>()
        while (!stopped && results.size < files.size) {
            val position = results.size + 1
            val uri = files[results.size]
            onFileStarted(GpxImportProgress(position = position, total = files.size))
            val answer = CompletableDeferred<Pair<String?, GpxImportResult>?>()
            val fileGate = GpxImportCommitGate()
            waiting = answer
            gate = fileGate
            reading = scope.launch(fileGate) {
                val result = import(uri)
                val name = if (result.saysSomething) nameInTime(scope, uri, nameOf) else null
                answer.complete(name to result)
            }
            // Null once stopped before the file was kept: it stays out, and the loop ends.
            answer.await()?.let { (name, result) ->
                results += GpxImportFileResult(position = position, fileName = name, result = result)
                onFileDone(summarize(results))
            }
        }
        waiting = null
        reading = null
        gate = null
        return GpxImportBatchOutcome(results = results, summary = summarize(results))
    }

    /**
     * What the provider calls [uri], waited for only [NAME_WAIT_MILLIS]: the hike is kept or the
     * reason known by now, and a provider that never answers must hold up neither. It is asked in
     * [scope], because its answer cannot be left behind from within.
     */
    private suspend fun nameInTime(scope: CoroutineScope, uri: String, nameOf: suspend (String) -> String?): String? {
        val name = scope.async { nameOf(uri) }
        return try {
            withTimeoutOrNull(NAME_WAIT_MILLIS) { displayableFileName(name.await()) }
        } finally {
            name.cancel()
        }
    }

    /** The summary of this batch before any file is read: every file to read counted as left out. */
    fun summaryBeforeStart(): GpxImportBatchSummary = summarize(emptyList())

    /** Stops after the files already imported; the file being read and those after it stay out. */
    fun stop() {
        stopped = true
        // A file whose hikes are being written is in the library: its answer is waited for.
        if (gate?.close() == false) return
        reading?.cancel()
        waiting?.complete(null)
    }

    private fun summarize(results: List<GpxImportFileResult>) = GpxImportBatchSummary(
        importedHikeCount = results.sumOf { it.hikes.size },
        notes = results.mapNotNull(::noteFor),
        stoppedCount = files.size - results.size,
        pastLimitCount = pastLimitCount,
        maxFiles = maxFiles
    )

    private fun noteFor(file: GpxImportFileResult): GpxImportFileNote? = when (val result = file.result) {
        is GpxImportResult.Failure -> GpxImportFileNote(file.position, file.fileName, failure = result.reason)
        is GpxImportResult.Success -> result.leftOutReport?.let { report ->
            GpxImportFileNote(
                position = file.position,
                fileName = file.fileName,
                placesPastLimit = report.placesPastLimit,
                photoMarkersPastLimit = report.photoMarkersPastLimit,
                photosLeftOut = report.photosLeftOut,
                unopenedPhotos = report.unopenedPhotos,
                tooLargePhotos = report.tooLargePhotos
            )
        }
    }
}

private val GpxImportResult.Success.leftOutReport: GpxImportReport?
    get() = GpxImportReport.of(this)?.takeIf { it.leavesSomethingOut }

/** Whether the hiker hears of the file by name: it failed, or its hike is not all it marked. */
private val GpxImportResult.saysSomething: Boolean
    get() = this is GpxImportResult.Failure || (this is GpxImportResult.Success && leftOutReport != null)

/**
 * How long a file's name is waited for once its import is over. Shorter than [SLOW_FILE_MILLIS], so
 * a refusal known at once is said before the notice that the file is being read would show.
 */
private const val NAME_WAIT_MILLIS = 300L

/** The longest file name a summary shows, in characters a reader sees, before it is cut with `…`. */
internal const val MAX_SHOWN_FILE_NAME_CHARACTERS = 80

/**
 * [raw], a name a document provider gave, made fit to stand on one line of a summary: control,
 * line-breaking and direction-changing characters, which could fake a line or turn the rest of the
 * line around, become spaces, and a long name is cut on a whole character with `…`. `null` when
 * nothing readable is left, so the summary names the file by its place in the pick instead.
 */
internal fun displayableFileName(raw: String?): String? {
    val cleaned = raw
        ?.map { symbol -> if (symbol.isHiddenInFileName()) ' ' else symbol }
        ?.joinToString(separator = "")
        ?.replace(RUN_OF_SPACES, " ")
    val cut = BoundedText.bounded(
        cleaned,
        maxCharacters = MAX_SHOWN_FILE_NAME_CHARACTERS,
        maxUtf8Bytes = MAX_SHOWN_FILE_NAME_CHARACTERS * UTF8_BYTES_PER_CHARACTER
    )
    return if (cut != null && cut.length < cleaned.orEmpty().trim().length) "$cut…" else cut
}

private fun Char.isHiddenInFileName(): Boolean = isISOControl() ||
    this == '\u2028' ||
    this == '\u2029' ||
    this in '\u202A'..'\u202E' ||
    this in '\u2066'..'\u2069' ||
    this == '\u200E' ||
    this == '\u200F' ||
    this == '\u061C'

private val RUN_OF_SPACES = Regex("\\s+")
private const val UTF8_BYTES_PER_CHARACTER = 4

/** A summary as the one string a saved-state bundle holds, file names and all. */
internal fun encodeBatchSummary(summary: GpxImportBatchSummary): String = Json.encodeToString(summary)

internal fun decodeBatchSummary(saved: String?): GpxImportBatchSummary? =
    saved?.let { runCatching { Json.decodeFromString<GpxImportBatchSummary>(it) }.getOrNull() }
