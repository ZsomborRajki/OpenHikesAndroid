package app.openhikes.core.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.ui.R
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.format.storageSizeText

/**
 * Transfer progress for an active offline download. A null fraction indicates verification, or a
 * Try Again that is still reading the server's list.
 * [isRetrying] while the download waits to try again after a connection error.
 */
data class OfflineDownloadProgress(val fraction: Float?, val label: String, val isRetrying: Boolean = false)

@Composable
fun offlineDownloadProgress(
    download: OfflineCountryDownload?,
    @StringRes pausedStatusResource: Int = R.string.offline_download_status_paused_conserving
): OfflineDownloadProgress? = when (download?.phase) {
    OfflineDownloadPhase.WAITING_FOR_WIFI ->
        download.progressWithStatus(stringResource(R.string.offline_download_status_waiting_wifi))

    OfflineDownloadPhase.PAUSED_CONSERVING ->
        download.progressWithStatus(stringResource(pausedStatusResource))

    OfflineDownloadPhase.RETRYING ->
        download.progressWithStatus(stringResource(R.string.offline_download_status_retrying)).copy(isRetrying = true)

    OfflineDownloadPhase.DOWNLOADING -> download.progressWithStatus(
        stringResource(
            R.string.offline_download_status_downloading,
            storageSizeText(download.writtenBytes),
            storageSizeText(download.totalBytes)
        )
    )

    OfflineDownloadPhase.STARTING, OfflineDownloadPhase.CHECKING ->
        OfflineDownloadProgress(null, stringResource(R.string.offline_download_status_checking))

    OfflineDownloadPhase.FAILED, null -> null
}

@Composable
private fun OfflineCountryDownload.progressWithStatus(status: String): OfflineDownloadProgress {
    val fraction = progressFraction
    val showPercent = totalBytes > 0L && (writtenBytes > 0L || phase == OfflineDownloadPhase.DOWNLOADING)
    val label = if (showPercent) {
        val percent = HikeMetricsFormatter.formatPercent(fraction.toDouble(), LocalConfiguration.current.locales[0])
        stringResource(R.string.offline_download_status_with_percent, percent, status)
    } else {
        status
    }
    return OfflineDownloadProgress(fraction, label)
}

/**
 * Exposes [progress] as the accessibility state of the action it is shown on. TalkBack says it by
 * itself when the download begins to wait for another try, and only then: the label holds still for
 * that whole wait, while the bytes of a running download, which change twice a second, stay quiet.
 */
fun SemanticsPropertyReceiver.offlineDownloadState(progress: OfflineDownloadProgress) {
    stateDescription = progress.label
    if (progress.isRetrying) liveRegion = LiveRegionMode.Polite
}

/** The parent action exposes [OfflineDownloadProgress.label] as its accessibility state. */
@Composable
fun OfflineDownloadProgressIndicator(
    progress: OfflineDownloadProgress,
    strokeWidth: Dp,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.clearAndSetSemantics {}, propagateMinConstraints = true) {
        val fraction = progress.fraction
        if (fraction == null) {
            CircularProgressIndicator(strokeWidth = strokeWidth)
        } else {
            CircularProgressIndicator(progress = { fraction }, strokeWidth = strokeWidth)
        }
    }
}
