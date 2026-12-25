package app.openhikes.feature.hikes

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.HikeId
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DismissTouchTarget = 48.dp
private val NoticeMaxWidth = 600.dp
private val NoticeMargin = 12.dp

/**
 * Presents what became of a GPX file another app handed OpenHikes, or the library imported: the
 * first imported hike opens through [onOpenHike] if the hiker chose nothing else while the file was
 * read, and is otherwise said in a notice with an Open action, leaving what they chose in front of
 * them. A file holding several tracks first asks which to keep in the library’s track choice sheet,
 * and a file that couldn’t become a hike explains why in a dialog of its own, using the library’s
 * import messages. A file that takes longer than a moment to read says so in a notice with Stop, as
 * several files do from the start. A file kept without everything it marked says what it left out in
 * a second dialog once any failure is dismissed, in the library’s words. Several files shared
 * together say what failed or was left out in one dialog for all of them. Dialogs rather than the
 * library’s banner, because the hiker may be on any screen when the file arrives.
 */
@Composable
fun IncomingGpxImportHost(
    onOpenHike: (HikeId) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: IncomingGpxImportViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val currentOnOpenHike by rememberUpdatedState(onOpenHike)
    LaunchedEffect(uiState.hikeToOpen) {
        val request = uiState.hikeToOpen ?: return@LaunchedEffect
        if (viewModel.onOpeningHike(request.token)) currentOnOpenHike(request.hikeId)
    }
    val progress = uiState.importProgress
    val landedNotice = uiState.landedNotice
    if (progress != null || landedNotice != null) {
        Box(modifier = modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Column(
                modifier = Modifier.align(Alignment.BottomCenter),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                progress?.let { ImportProgressNotice(notice = it, onStop = viewModel::onStopImport) }
                landedNotice?.let { notice ->
                    ImportedHikeNoticeHost(
                        notice = notice,
                        onOpen = {
                            viewModel.onDismissLandedNotice(notice.token)
                            currentOnOpenHike(notice.hikeId)
                        },
                        onDismiss = { viewModel.onDismissLandedNotice(notice.token) }
                    )
                }
            }
        }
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
    val summary = uiState.importSummary
    when {
        // A dialog of its own for each, so the next is seen, and read out, as a new one.
        failure != null -> key(failure.token) {
            GpxImportFailureDialog(
                failure = failure.reason,
                fileName = failure.fileName,
                onDismiss = { viewModel.onDismissFailure(failure.token) }
            )
        }
        report != null -> key(report.token) {
            GpxImportReportDialog(report.report, onDismiss = { viewModel.onDismissImportReport(report.token) })
        }
        summary != null -> key(summary.token) {
            GpxImportSummaryDialog(
                summary = summary.summary,
                onDismiss = { viewModel.onDismissImportSummary(summary.token) }
            )
        }
    }
}

/**
 * Says an imported hike was kept without taking the map, in a Material 3 snackbar at the foot of the
 * window, with an Open action and a Close button. A snackbar rather than a dialog, because the
 * hiker is busy with something they chose since.
 *
 * It goes after the long snackbar time rather than staying, because at the foot of the window it
 * covers the bottom of the sheet on a phone, and the map credits and the capsule of a recording or
 * walk beside the side panel; the hike stays in the library either way. With TalkBack on it stays
 * until Open or Close is used, as Material's own snackbars with an action do, so nobody has to
 * reach the action in time.
 */
@Composable
private fun ImportedHikeNoticeHost(notice: ImportedHikeNotice, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val hostState = remember { SnackbarHostState() }
    val message = if (notice.hikeCount == 1) {
        stringResource(R.string.hikes_import_landed, notice.title)
    } else {
        pluralStringResource(R.plurals.hikes_import_report_imported, notice.hikeCount, notice.hikeCount)
    }
    val context = LocalContext.current
    val visuals = ImportedHikeNoticeVisuals(
        message = message,
        actionLabel = stringResource(R.string.hikes_import_landed_open),
        duration = if (context.isTouchExplorationEnabled()) SnackbarDuration.Indefinite else SnackbarDuration.Long
    )
    val currentOnOpen by rememberUpdatedState(onOpen)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(notice.token) {
        when (hostState.showSnackbar(visuals)) {
            SnackbarResult.ActionPerformed -> currentOnOpen()
            SnackbarResult.Dismissed -> currentOnDismiss()
        }
    }
    SnackbarHost(hostState = hostState) { data ->
        Snackbar(
            modifier = Modifier.widthIn(max = NoticeMaxWidth).padding(NoticeMargin),
            action = {
                TextButton(
                    onClick = data::performAction,
                    modifier = Modifier
                        .defaultMinSize(minWidth = DismissTouchTarget, minHeight = DismissTouchTarget)
                        .testTag(OpenHikesTestTags.GPX_IMPORT_LANDED_OPEN)
                ) {
                    Text(text = data.visuals.actionLabel.orEmpty())
                }
            },
            dismissAction = {
                IconButton(
                    onClick = data::dismiss,
                    modifier = Modifier.testTag(OpenHikesTestTags.GPX_IMPORT_LANDED_DISMISS)
                ) {
                    Icon(
                        painter = painterResource(OpenHikesIcons.Close),
                        contentDescription = stringResource(R.string.hikes_error_dismiss)
                    )
                }
            }
        ) {
            Text(
                text = data.visuals.message,
                modifier = Modifier.testTag(OpenHikesTestTags.GPX_IMPORT_LANDED_MESSAGE)
            )
        }
    }
}

private data class ImportedHikeNoticeVisuals(
    override val message: String,
    override val actionLabel: String,
    override val duration: SnackbarDuration
) : SnackbarVisuals {
    override val withDismissAction: Boolean = true
}

private fun Context.isTouchExplorationEnabled(): Boolean =
    getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

/**
 * Says that a file is being read, or which of several shared together, in a Material 3 snackbar at
 * the foot of the window with Stop, which keeps the files already imported. It stays while they
 * are read, so slow cloud files never leave the hiker with nothing on the screen. TalkBack reads it
 * out for a single file only: a hundred files would be a hundred announcements.
 */
@Composable
private fun ImportProgressNotice(notice: IncomingImportProgress, onStop: (Long) -> Unit) {
    val progress = notice.progress
    Snackbar(
        modifier = Modifier
            .widthIn(max = NoticeMaxWidth)
            .padding(NoticeMargin)
            .semantics { if (progress.total == 1) liveRegion = LiveRegionMode.Polite }
            .testTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_NOTICE),
        action = {
            TextButton(
                onClick = { onStop(notice.token) },
                modifier = Modifier
                    .defaultMinSize(minWidth = DismissTouchTarget, minHeight = DismissTouchTarget)
                    .testTag(OpenHikesTestTags.GPX_IMPORT_PROGRESS_STOP)
            ) {
                Text(text = stringResource(R.string.hikes_import_stop))
            }
        }
    ) {
        Text(
            text = if (progress.total == 1) {
                stringResource(R.string.hikes_importing)
            } else {
                stringResource(R.string.hikes_importing_file_of, progress.position, progress.total)
            }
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
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .testTag(OpenHikesTestTags.GPX_IMPORT_REPORT_MESSAGE)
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
 * Material 3 alert saying, once for several GPX files shared to OpenHikes together, how many hikes
 * they made and which files failed or left something out, naming each.
 */
@Composable
fun GpxImportSummaryDialog(summary: GpxImportBatchSummary, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_DIALOG),
        title = { Text(text = stringResource(R.string.hikes_import_report_title)) },
        text = {
            Text(
                text = batchSummaryLines(summary).joinToString(separator = "\n"),
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .testTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_MESSAGE)
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = DismissTouchTarget, minHeight = DismissTouchTarget)
                    .testTag(OpenHikesTestTags.GPX_IMPORT_SUMMARY_DISMISS)
            ) {
                Text(text = stringResource(R.string.hikes_open_gpx_failed_dismiss))
            }
        }
    )
}

/**
 * Material 3 alert explaining why a GPX file handed to OpenHikes couldn’t be imported, naming it by
 * [fileName] when its provider gives one: two files can fail for the same reason, and the hiker
 * should see that the second alert is not the first one again.
 */
@Composable
fun GpxImportFailureDialog(failure: GpxImportFailure, fileName: String?, onDismiss: () -> Unit) {
    val reason = importErrorText(failure)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.GPX_IMPORT_FAILURE_DIALOG),
        title = { Text(text = stringResource(R.string.hikes_open_gpx_failed_title)) },
        text = { Text(text = namedFileLine(fileName, reason) ?: reason) },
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
