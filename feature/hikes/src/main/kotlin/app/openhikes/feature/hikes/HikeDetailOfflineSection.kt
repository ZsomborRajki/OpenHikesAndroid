package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.OfflineCountryDownload
import app.openhikes.core.model.OfflineDownloadFailure
import app.openhikes.core.model.OfflineDownloadPhase
import app.openhikes.core.model.OfflineRouteSaving
import app.openhikes.core.ui.components.OfflineDownloadProgressIndicator
import app.openhikes.core.ui.components.offlineDownloadProgress
import app.openhikes.core.ui.components.offlineDownloadState
import app.openhikes.core.ui.format.storageSizeText
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val TouchTargetMinSize = 48.dp
private val SpinnerSize = 18.dp
private val SpinnerStrokeWidth = 2.dp
private val StatusHorizontalPadding = 16.dp
private val StatusVerticalPadding = 8.dp
private val StatusIconSpacing = 12.dp
private val StatusIconSize = 24.dp

/**
 * Hike Detail offline maps action for the countries crossed by this trail. While a crossed country is
 * missing, downloading or failed it is a button opening [HikeOfflineCountryDialog]; once nothing is
 * left to download it is a status saying the route is saved, or only partly saved where part of it
 * lies outside every downloadable area, so it never offers a button that does nothing.
 */
@Composable
internal fun HikeOfflineCountryButton(
    coverage: HikeOfflineCoverageState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (coverage.canOpenDialog) {
        HikeOfflineCountryActionButton(coverage = coverage, onClick = onClick, modifier = modifier)
    } else {
        HikeOfflineSavedStatus(saving = coverage.saving, modifier = modifier)
    }
}

@Composable
private fun HikeOfflineCountryActionButton(
    coverage: HikeOfflineCoverageState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeDownload = coverage.activeDownload
    val progress = offlineDownloadProgress(activeDownload)
    val savedStateText = resolveStateDescription(coverage)
    val accessibilityLabel = stringResource(R.string.hike_detail_offline_content_description)

    OutlinedButton(
        onClick = onClick,
        enabled = coverage.crossed.isNotEmpty(),
        modifier = modifier
            .defaultMinSize(minHeight = TouchTargetMinSize)
            .semantics {
                contentDescription = accessibilityLabel
                if (progress != null) offlineDownloadState(progress) else stateDescription = savedStateText
            }
            .testTag(OpenHikesTestTags.OFFLINE_COUNTRY_BUTTON)
    ) {
        if (progress != null) {
            OfflineDownloadProgressIndicator(
                progress = progress,
                strokeWidth = SpinnerStrokeWidth,
                modifier = Modifier.size(SpinnerSize)
            )
        } else {
            val isFailed = activeDownload?.phase == OfflineDownloadPhase.FAILED
            Icon(
                painter = painterResource(if (isFailed) OpenHikesIcons.Warning else OpenHikesIcons.Download),
                contentDescription = null,
                tint = if (isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
        }
        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
        if (progress != null) {
            // The action already exposes this status through stateDescription.
            Box(modifier = Modifier.clearAndSetSemantics {}) {
                Text(text = progress.label, textAlign = TextAlign.Center)
            }
        } else {
            Text(text = stringResource(R.string.hike_detail_offline_action_label), maxLines = 1)
        }
    }
}

/**
 * Read-only status for a route with nothing left to download. TalkBack reads it as one element,
 * "Offline Maps" with the saving as its state, and offers no action on it.
 */
@Composable
private fun HikeOfflineSavedStatus(saving: OfflineRouteSaving, modifier: Modifier = Modifier) {
    val isWhole = saving == OfflineRouteSaving.WHOLE
    val title = stringResource(R.string.hike_detail_offline_dialog_title)
    val stateText = stringResource(
        if (isWhole) R.string.hike_detail_offline_saved else R.string.hike_detail_offline_partly_saved
    )
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
        modifier = modifier
            .defaultMinSize(minHeight = TouchTargetMinSize)
            // Tagged ahead of clearAndSetSemantics, which would otherwise clear the tag with the texts.
            .testTag(OpenHikesTestTags.OFFLINE_COUNTRY_STATUS)
            .clearAndSetSemantics {
                contentDescription = title
                stateDescription = stateText
            }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = StatusHorizontalPadding, vertical = StatusVerticalPadding)
        ) {
            Icon(
                painter = painterResource(if (isWhole) OpenHikesIcons.CheckCircle else OpenHikesIcons.Info),
                contentDescription = null,
                tint = if (isWhole) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(StatusIconSize)
            )
            Spacer(modifier = Modifier.width(StatusIconSpacing))
            // Stacked rather than side by side, so long translations at large text wrap in place.
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stateText,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/**
 * Dialog offering downloads for every missing country crossed by the hike route, or retry/cancel
 * controls when a crossed country is already downloading or failed.
 */
@Composable
internal fun HikeOfflineCountryDialog(
    coverage: HikeOfflineCoverageState,
    onDownloadCountry: (String) -> Unit,
    onRetryCountry: (String) -> Unit,
    onCancelCountry: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val active = coverage.activeDownload
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG),
        title = { Text(text = stringResource(R.string.hike_detail_offline_dialog_title)) },
        text = {
            // The title and Close stay put while the message and every country, retry and cancel
            // action scroll, so a short window or large text never leaves one out of reach. A divider
            // shows at each edge with more beyond it, as Material's scrolling dialogs do, so a row cut
            // exactly at the edge still reads as more to scroll to.
            val scrollState = rememberScrollState()
            Column {
                ScrollEdgeDivider(
                    isShown = scrollState.canScrollBackward,
                    tag = OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG_MORE_ABOVE
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(scrollState)
                ) {
                    OfflineDialogMessage(active)
                    if (active != null) {
                        ActiveDownloadDialogActions(
                            countryId = active.country.id,
                            isFailed = active.phase == OfflineDownloadPhase.FAILED,
                            onRetryCountry = onRetryCountry,
                            onCancelCountry = onCancelCountry,
                            onDismiss = onDismiss
                        )
                    } else {
                        MissingCountriesDialogActions(
                            coverage = coverage,
                            onDownloadCountry = onDownloadCountry,
                            onDismiss = onDismiss
                        )
                    }
                }
                ScrollEdgeDivider(
                    isShown = scrollState.canScrollForward,
                    tag = OpenHikesTestTags.OFFLINE_COUNTRY_DIALOG_MORE_BELOW
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = TouchTargetMinSize)
            ) {
                Text(text = stringResource(R.string.hike_detail_offline_close))
            }
        }
    )
}

/**
 * What the dialog says of the download, or of the choice when there is none. TalkBack says it by itself
 * once, when the wait for another try begins: the label holds still for the whole wait.
 */
@Composable
private fun OfflineDialogMessage(active: OfflineCountryDownload?) {
    val progress = offlineDownloadProgress(
        active,
        pausedStatusResource = R.string.hike_detail_offline_paused_conserving
    )
    Text(
        text = if (active?.phase == OfflineDownloadPhase.FAILED) {
            failureCopy(active.failure)
        } else {
            progress?.label ?: stringResource(R.string.hike_detail_offline_dialog_body)
        },
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.semantics {
            if (progress?.isRetrying == true) liveRegion = LiveRegionMode.Polite
        }
    )
}

/** Keeps its line's height whether shown or not, so the content never shifts as a divider comes and goes. */
@Composable
private fun ScrollEdgeDivider(isShown: Boolean, tag: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(DividerDefaults.Thickness)
    ) {
        if (isShown) HorizontalDivider(modifier = Modifier.testTag(tag))
    }
}

@Composable
private fun ActiveDownloadDialogActions(
    countryId: String,
    isFailed: Boolean,
    onRetryCountry: (String) -> Unit,
    onCancelCountry: (String) -> Unit,
    onDismiss: () -> Unit
) {
    if (isFailed) {
        FilledTonalButton(
            onClick = {
                onRetryCountry(countryId)
                onDismiss()
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TouchTargetMinSize)
        ) {
            Text(text = stringResource(R.string.hike_detail_offline_retry))
        }
    }
    OutlinedButton(
        onClick = {
            onCancelCountry(countryId)
            onDismiss()
        },
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = TouchTargetMinSize)
    ) {
        Text(
            text = stringResource(R.string.hike_detail_offline_cancel_download),
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun MissingCountriesDialogActions(
    coverage: HikeOfflineCoverageState,
    onDownloadCountry: (String) -> Unit,
    onDismiss: () -> Unit
) {
    coverage.missing.forEach { country ->
        val byteCount = coverage.missingByteCounts[country.id]
            ?: country.byteCount(withDetail = coverage.includesDetail, withElevation = coverage.includesElevation)
        val sizeText = storageSizeText(byteCount)
        FilledTonalButton(
            onClick = {
                onDownloadCountry(country.id)
                onDismiss()
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TouchTargetMinSize)
        ) {
            Text(
                text = stringResource(
                    R.string.hike_detail_offline_download_country,
                    country.fullName(),
                    sizeText
                )
            )
        }
    }
}

@Composable
private fun resolveStateDescription(coverage: HikeOfflineCoverageState): String {
    val active = coverage.activeDownload
    return when {
        active?.phase == OfflineDownloadPhase.FAILED -> failureCopy(active.failure)
        coverage.saving == OfflineRouteSaving.WHOLE -> stringResource(R.string.hike_detail_offline_saved)
        coverage.saving == OfflineRouteSaving.PART -> stringResource(R.string.hike_detail_offline_partly_saved)
        else -> stringResource(R.string.hike_detail_offline_not_saved)
    }
}

@Composable
private fun failureCopy(failure: OfflineDownloadFailure?): String = when (failure) {
    OfflineDownloadFailure.SPACE -> stringResource(R.string.hike_detail_offline_error_space)
    OfflineDownloadFailure.DAMAGED -> stringResource(R.string.hike_detail_offline_error_damaged)
    OfflineDownloadFailure.CONSERVING -> stringResource(R.string.hike_detail_offline_error_conserving)
    OfflineDownloadFailure.CONNECTION, null -> stringResource(R.string.hike_detail_offline_error_connection)
}
