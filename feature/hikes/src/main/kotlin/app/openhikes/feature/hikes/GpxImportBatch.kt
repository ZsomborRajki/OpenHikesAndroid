package app.openhikes.feature.hikes

import androidx.compose.runtime.Immutable
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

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
    val photosLeftOut: Int = 0
) {
    /** What the file left out, in the shape [leftOutSentences] reads. */
    val leftOut: GpxImportReport
        get() = GpxImportReport(
            importedCount = 0,
            offeredTrackCount = 0,
            placesPastLimit = placesPastLimit,
            photoMarkersPastLimit = photoMarkersPastLimit,
            photosLeftOut = photosLeftOut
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

/** One file a batch read to the end, under the name its provider gives it. */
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
 * Imports the files of one pick or share one after another, so only one file is ever held in
 * memory, each through the single-file import with its limits and track choice. A file that fails
 * never stops the others, and the same document picked twice (or named twice by one share) is read
 * once. Files past [maxFiles] are left unread and counted.
 *
 * [stop] ends the batch at once, keeping every file already imported: the file being read is
 * abandoned, even a cloud file whose provider never answers, and the rest are left unread. Its
 * read is cancelled, so its hike is not kept once its provider answers.
 */
internal class GpxImportBatch(requested: List<String>, maxFiles: Int = MAX_FILES_PER_IMPORT) {
    private val distinct = requested.distinct()
    val files: List<String> = distinct.take(maxFiles)
    private val pastLimitCount = distinct.size - files.size
    private val maxFiles = maxFiles

    private var stopped = false
    private var waiting: CompletableDeferred<Pair<String?, GpxImportResult>?>? = null
    private var reading: Job? = null

    /** Whether this is one file, which says its outcome the way a lone import always has. */
    val isSingleFile: Boolean
        get() = distinct.size == 1

    /**
     * Reads every file in turn and returns what became of them. Each read runs in [scope] rather
     * than in the caller, so [stop] need not wait for a provider that never answers.
     */
    suspend fun run(
        scope: CoroutineScope,
        nameOf: suspend (String) -> String?,
        import: suspend (String) -> GpxImportResult,
        onFileStarted: (GpxImportProgress) -> Unit = {}
    ): GpxImportBatchOutcome {
        val results = mutableListOf<GpxImportFileResult>()
        while (!stopped && results.size < files.size) {
            val position = results.size + 1
            val uri = files[results.size]
            onFileStarted(GpxImportProgress(position = position, total = files.size))
            val answer = CompletableDeferred<Pair<String?, GpxImportResult>?>()
            waiting = answer
            reading = scope.launch {
                val name = nameOf(uri)
                answer.complete(name to import(uri))
            }
            // Null once stopped: the file being read stays out, and the loop ends.
            answer.await()?.let { (name, result) ->
                results += GpxImportFileResult(position = position, fileName = name, result = result)
            }
        }
        waiting = null
        reading = null
        return GpxImportBatchOutcome(results = results, summary = summarize(results))
    }

    /** Stops after the files already imported; the file being read and those after it stay out. */
    fun stop() {
        stopped = true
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
        is GpxImportResult.Success -> GpxImportReport.of(result)?.takeIf { it.leavesSomethingOut }?.let { report ->
            GpxImportFileNote(
                position = file.position,
                fileName = file.fileName,
                placesPastLimit = report.placesPastLimit,
                photoMarkersPastLimit = report.photoMarkersPastLimit,
                photosLeftOut = report.photosLeftOut
            )
        }
    }
}
