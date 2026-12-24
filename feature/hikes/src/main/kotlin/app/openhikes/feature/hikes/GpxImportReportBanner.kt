package app.openhikes.feature.hikes

import androidx.annotation.PluralsRes
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.ui.testing.OpenHikesTestTags

/** What the last import or batch of imports did, each until the hiker closes it. */
@Composable
internal fun LibraryImportBanners(
    uiState: HikeLibraryUiState,
    onDismissImportReport: () -> Unit,
    onDismissImportSummary: () -> Unit
) {
    uiState.importReport?.let { report ->
        Spacer(modifier = Modifier.height(BannerSpacing))
        ImportReportBanner(report = report, onDismiss = onDismissImportReport)
    }
    uiState.importSummary?.let { summary ->
        Spacer(modifier = Modifier.height(BannerSpacing))
        ImportSummaryBanner(summary = summary, onDismiss = onDismissImportSummary)
    }
}

/**
 * What a finished import made and left out, in the tonal colors of news rather than of an error.
 */
@Composable
internal fun ImportReportBanner(report: GpxImportReport, onDismiss: () -> Unit) {
    val made = if (report.importedCount < report.offeredTrackCount) {
        pluralStringResource(
            R.plurals.hikes_import_report_imported_of,
            report.offeredTrackCount,
            report.importedCount,
            report.offeredTrackCount
        )
    } else {
        pluralStringResource(R.plurals.hikes_import_report_imported, report.importedCount, report.importedCount)
    }
    LibraryBanner(
        message = (listOf(made) + leftOutSentences(report)).joinToString(separator = " "),
        onDismiss = onDismiss,
        tag = OpenHikesTestTags.HIKE_IMPORT_REPORT,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        // File names can be long, and longer still at 200% font.
        maxMessageHeight = if (report.namesPhotos) MessageMaxHeight else Dp.Unspecified
    )
}

/**
 * One sentence for each thing [report] left out, in a fixed order: places past their cap, photo
 * markers past theirs, then an archive's photos whose credit could not be kept, those Android cannot
 * open, and those too large. Empty when it left nothing out. The library's banner and the dialog for
 * a file another app handed over both say it.
 */
@Composable
internal fun leftOutSentences(report: GpxImportReport): List<String> = buildList {
    if (report.placesPastLimit > 0) {
        add(
            pluralStringResource(
                R.plurals.hikes_import_report_past_limit,
                report.placesPastLimit,
                report.placesPastLimit
            )
        )
    }
    if (report.photoMarkersPastLimit > 0) {
        add(
            pluralStringResource(
                R.plurals.hikes_import_report_photo_markers_past_limit,
                report.photoMarkersPastLimit,
                report.photoMarkersPastLimit
            )
        )
    }
    if (report.photosLeftOut > 0) {
        add(
            pluralStringResource(
                R.plurals.hikes_import_report_photos_left_out,
                report.photosLeftOut,
                report.photosLeftOut
            )
        )
    }
    val unopened = report.unopenedPhotos
    if (unopened.count > 0) add(namedPhotosSentence(R.plurals.hikes_import_report_photos_unopened, unopened))
    val tooLarge = report.tooLargePhotos
    if (tooLarge.count > 0) add(namedPhotosSentence(R.plurals.hikes_import_report_photos_too_large, tooLarge))
}

/** The [sentence] that says how many [photos] were left out, and which. */
@Composable
private fun namedPhotosSentence(@PluralsRes sentence: Int, photos: LeftOutPhotos): String =
    pluralStringResource(sentence, photos.count, photos.count, shownFileNames(photos))

/** The names [photos] keeps, each isolated as [namedFileLine] does, and `…` for the files past them. */
private fun shownFileNames(photos: LeftOutPhotos): String {
    val bidi = BidiFormatter.getInstance()
    val names = photos.fileNames.joinToString { bidi.unicodeWrap(it) }
    return if (photos.fileNames.size < photos.count) "$names…" else names
}

/**
 * What several files picked together became, in one banner however many there were: in the colors
 * of an error when a file failed, of news otherwise. One live region, so TalkBack reads it once.
 */
@Composable
internal fun ImportSummaryBanner(summary: GpxImportBatchSummary, onDismiss: () -> Unit) {
    val hasFailure = summary.failures.isNotEmpty()
    LibraryBanner(
        message = batchSummaryLines(summary).joinToString(separator = "\n"),
        onDismiss = onDismiss,
        tag = OpenHikesTestTags.HIKE_IMPORT_SUMMARY,
        containerColor = if (hasFailure) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (hasFailure) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        // A hundred failed files, or one at 200% font in the side panel, scroll inside the banner.
        maxMessageHeight = MessageMaxHeight
    )
}

private val MessageMaxHeight = 160.dp
private val BannerSpacing = 12.dp

/**
 * The lines of a [GpxImportBatchSummary], in the order a hiker checks them: how many hikes the files
 * made, how many files failed and each one's name and reason, each file that left places or photos
 * out and what, then the files a stop or the file limit kept from being read. The banner in the
 * library and the dialog for files shared from another app both say it.
 */
@Composable
internal fun batchSummaryLines(summary: GpxImportBatchSummary): List<String> = buildList {
    add(
        if (summary.importedHikeCount == 0) {
            stringResource(R.string.hikes_import_batch_none)
        } else {
            pluralStringResource(
                R.plurals.hikes_import_report_imported,
                summary.importedHikeCount,
                summary.importedHikeCount
            )
        }
    )
    val failures = summary.failures
    if (failures.isNotEmpty()) {
        add(pluralStringResource(R.plurals.hikes_import_batch_failed, failures.size, failures.size))
    }
    failures.forEach { note ->
        add(fileLine(note, importErrorText(checkNotNull(note.failure))))
    }
    summary.leftOut.forEach { note ->
        add(fileLine(note, leftOutSentences(note.leftOut).joinToString(separator = " ")))
    }
    if (summary.stoppedCount > 0) {
        add(pluralStringResource(R.plurals.hikes_import_batch_stopped, summary.stoppedCount, summary.stoppedCount))
    }
    if (summary.pastLimitCount > 0) {
        add(
            pluralStringResource(
                R.plurals.hikes_import_batch_past_limit,
                summary.pastLimitCount,
                summary.pastLimitCount,
                summary.maxFiles
            )
        )
    }
}

@Composable
private fun fileLine(note: GpxImportFileNote, text: String): String = namedFileLine(note.fileName, text)
    ?: stringResource(
        R.string.hikes_import_batch_file_line,
        stringResource(R.string.hikes_import_batch_unnamed_file, note.position),
        text
    )

/** [text] said of the file called [fileName], or `null` when it has no name to say. */
@Composable
internal fun namedFileLine(fileName: String?, text: String): String? {
    // Isolated, so a right-to-left name never turns the reason after it around.
    val name = fileName?.takeIf { it.isNotBlank() }?.let { BidiFormatter.getInstance().unicodeWrap(it) }
    return name?.let { stringResource(R.string.hikes_import_batch_file_line, it, text) }
}
