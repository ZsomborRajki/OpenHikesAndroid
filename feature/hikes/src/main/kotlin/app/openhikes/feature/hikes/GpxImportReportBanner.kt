package app.openhikes.feature.hikes

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import app.openhikes.core.ui.testing.OpenHikesTestTags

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
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    )
}

/**
 * One sentence for each thing [report] left out, in a fixed order: places past their cap, photo
 * markers past theirs, then an archive's photos whose credit could not be kept. Empty when it left
 * nothing out. The library's banner and the dialog for a file another app handed over both say it.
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
}
