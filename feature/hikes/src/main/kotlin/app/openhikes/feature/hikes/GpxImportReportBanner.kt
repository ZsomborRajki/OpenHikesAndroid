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
    val sentences = buildList {
        add(
            if (report.importedCount < report.offeredTrackCount) {
                pluralStringResource(
                    R.plurals.hikes_import_report_imported_of,
                    report.offeredTrackCount,
                    report.importedCount,
                    report.offeredTrackCount
                )
            } else {
                pluralStringResource(R.plurals.hikes_import_report_imported, report.importedCount, report.importedCount)
            }
        )
        if (report.waypointsOffTrack > 0) {
            add(
                pluralStringResource(
                    R.plurals.hikes_import_report_off_track,
                    report.waypointsOffTrack,
                    report.waypointsOffTrack
                )
            )
        }
        if (report.placesPastLimit > 0) {
            add(
                pluralStringResource(
                    R.plurals.hikes_import_report_past_limit,
                    report.placesPastLimit,
                    report.placesPastLimit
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
    LibraryBanner(
        message = sentences.joinToString(separator = " "),
        onDismiss = onDismiss,
        tag = OpenHikesTestTags.HIKE_IMPORT_REPORT,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    )
}
