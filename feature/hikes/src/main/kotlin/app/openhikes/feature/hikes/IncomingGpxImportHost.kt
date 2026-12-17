package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DismissTouchTarget = 48.dp

/**
 * Presents what became of a GPX file another app handed OpenHikes: the first imported hike opens
 * through [onOpenHike], a file holding several tracks first asks which to keep in the library’s
 * track choice sheet, and a file that couldn’t become a hike explains why in a dialog, using the
 * library’s import messages. A file kept without everything it marked says what it left out in a
 * second dialog once any failure is dismissed, in the library’s words. Dialogs rather than the
 * library’s banner, because the hiker may be on any screen when the file arrives.
 */
@Composable
fun IncomingGpxImportHost(onOpenHike: (HikeId) -> Unit, viewModel: IncomingGpxImportViewModel = hiltViewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val currentOnOpenHike by rememberUpdatedState(onOpenHike)
    LaunchedEffect(uiState.hikeToOpen) {
        val request = uiState.hikeToOpen ?: return@LaunchedEffect
        viewModel.onHikeOpened(request.token)
        currentOnOpenHike(request.hikeId)
    }
    uiState.trackChoice?.let { choice ->
        GpxTrackChoiceSheet(
            state = choice,
            distanceUnit = uiState.distanceUnit,
            onToggleTrack = viewModel::onToggleTrack,
            onConfirm = viewModel::onConfirmTrackChoice,
            onCancel = viewModel::onCancelTrackChoice
        )
    }
    val failure = uiState.failure
    val report = uiState.importReport
    when {
        failure != null -> GpxImportFailureDialog(failure = failure, onDismiss = viewModel::onDismissFailure)
        report != null -> GpxImportReportDialog(
            report = report.report,
            onDismiss = { viewModel.onDismissImportReport(report.token) }
        )
    }
}

/**
 * Material 3 alert saying what a GPX file handed to OpenHikes left out, after its hike was kept:
 * news rather than a fault, in one message however many things it left out.
 */
@Composable
fun GpxImportReportDialog(report: GpxImportReport, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DIALOG),
        title = { Text(text = stringResource(R.string.hikes_import_report_title)) },
        text = {
            Text(
                text = leftOutSentences(report).joinToString(separator = " "),
                modifier = Modifier.testTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE)
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = DismissTouchTarget, minHeight = DismissTouchTarget)
                    .testTag(OpenHikesTestTags.GPX_IMPORT_REPORT_DISMISS)
            ) {
                Text(text = stringResource(R.string.hikes_open_gpx_failed_dismiss))
            }
        }
    )
}

/**
 * Material 3 alert explaining why a GPX file handed to OpenHikes couldn’t be imported.
 */
@Composable
fun GpxImportFailureDialog(failure: GpxImportFailure, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DIALOG),
        title = { Text(text = stringResource(R.string.hikes_open_gpx_failed_title)) },
        text = { Text(text = importErrorText(failure)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = DismissTouchTarget, minHeight = DismissTouchTarget)
                    .testTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DISMISS)
            ) {
                Text(text = stringResource(R.string.hikes_open_gpx_failed_dismiss))
            }
        }
    )
}
