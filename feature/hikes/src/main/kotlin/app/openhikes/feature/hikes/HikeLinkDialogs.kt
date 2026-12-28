package app.openhikes.feature.hikes

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.data.HikeLinkFailure
import app.openhikes.core.ui.share.PhotoShareSheet
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val LinkDialogTouchTargetMin = 48.dp

/**
 * What a hike's link request brings up: Android's share sheet with the link, the question before a
 * link is stopped, or a message saying what went wrong.
 */
@Composable
internal fun HikeLinkStageEffects(stage: HikeLinkStage, actions: HikeLinkActions) {
    val context = LocalContext.current
    val sheetTitle = stringResource(R.string.hike_detail_share_sheet_title)
    LaunchedEffect(stage) {
        val ready = stage as? HikeLinkStage.Ready ?: return@LaunchedEffect
        actions.onShareSheetOpened(
            PhotoShareSheet.openText(
                context = context,
                text = ready.url,
                chooserTitle = sheetTitle,
                previewTitle = ready.title,
                subject = ready.title
            )
        )
    }
    when (stage) {
        HikeLinkStage.ConfirmingStop -> StopSharingLinkDialog(onConfirm = actions::stop, onDismiss = actions::dismiss)

        is HikeLinkStage.ShareFailed -> HikeLinkMessageDialog(
            title = failureTitle(stage.failure),
            body = failureBody(stage.failure),
            onDismiss = actions::dismiss
        )

        HikeLinkStage.StopFailed -> HikeLinkMessageDialog(
            title = R.string.hike_link_stop_failed_title,
            body = R.string.hike_link_stop_failed_body,
            onDismiss = actions::dismiss
        )

        else -> Unit
    }
}

@StringRes
private fun failureTitle(failure: HikeLinkFailure): Int = when (failure) {
    HikeLinkFailure.OFFLINE -> R.string.shared_hike_offline_title
    HikeLinkFailure.DATA_SAVER -> R.string.shared_hike_data_saver_title
    HikeLinkFailure.NOTHING_TO_SHARE -> R.string.hike_link_no_route_title
    HikeLinkFailure.BUSY, HikeLinkFailure.UNAVAILABLE -> R.string.hike_link_failed_title
}

@StringRes
private fun failureBody(failure: HikeLinkFailure): Int = when (failure) {
    HikeLinkFailure.OFFLINE -> R.string.hike_link_offline_body
    HikeLinkFailure.DATA_SAVER -> R.string.hike_link_data_saver_body
    HikeLinkFailure.NOTHING_TO_SHARE -> R.string.hike_link_no_route_body
    HikeLinkFailure.BUSY, HikeLinkFailure.UNAVAILABLE -> R.string.hike_link_failed_body
}

@Composable
private fun StopSharingLinkDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.HIKE_LINK_STOP_DIALOG),
        title = { Text(text = stringResource(R.string.hike_link_stop_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(text = stringResource(R.string.hike_link_stop_body))
                Text(text = stringResource(R.string.hike_link_delete_note))
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier
                    .defaultMinSize(minHeight = LinkDialogTouchTargetMin)
                    .testTag(OpenHikesTestTags.HIKE_LINK_STOP_CONFIRM_BUTTON)
            ) {
                Text(
                    text = stringResource(R.string.hike_link_stop_confirm),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.defaultMinSize(minHeight = LinkDialogTouchTargetMin)) {
                Text(text = stringResource(R.string.hikes_delete_cancel))
            }
        }
    )
}

@Composable
private fun HikeLinkMessageDialog(@StringRes title: Int, @StringRes body: Int, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.HIKE_LINK_MESSAGE_DIALOG),
        title = { Text(text = stringResource(title)) },
        text = { Text(text = stringResource(body)) },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.defaultMinSize(minHeight = LinkDialogTouchTargetMin)) {
                Text(text = stringResource(R.string.hikes_open_gpx_failed_dismiss))
            }
        }
    )
}
