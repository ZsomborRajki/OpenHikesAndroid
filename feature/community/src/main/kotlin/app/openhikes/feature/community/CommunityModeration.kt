package app.openhikes.feature.community

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.CommunityReport
import app.openhikes.core.ui.testing.PublishedHikeTestTags

private val ModerationTouchTarget = 48.dp

/**
 * What a hiker can do about something another hiker published, on the screen that shows it and
 * never on a row, as on iOS: report it to the person who reviews what is published, or block its
 * author on this device. Behind one More button, so neither is mistaken for the screen's own
 * actions; Block asks first.
 *
 * [reportLabel] names what is reported (the hike, or a photo); [authorName] names who is blocked.
 */
@Composable
internal fun CommunityModerationMenu(
    reportLabel: String,
    authorName: String,
    blockMessage: String,
    onReport: () -> Unit,
    onBlock: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    moreTestTag: String = PublishedHikeTestTags.COMMUNITY_PREVIEW_MORE
) {
    var isExpanded by rememberSaveable { mutableStateOf(false) }
    var isConfirmingBlock by rememberSaveable { mutableStateOf(false) }
    val blockLabel = if (authorName.isBlank()) {
        stringResource(R.string.community_block_unnamed)
    } else {
        stringResource(R.string.community_block_named, authorName)
    }
    Box(modifier = modifier) {
        IconButton(
            onClick = { isExpanded = true },
            modifier = Modifier
                .defaultMinSize(minWidth = ModerationTouchTarget, minHeight = ModerationTouchTarget)
                .testTag(moreTestTag)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.MoreHoriz),
                contentDescription = stringResource(R.string.community_preview_more),
                tint = tint
            )
        }
        DropdownMenu(expanded = isExpanded, onDismissRequest = { isExpanded = false }) {
            DropdownMenuItem(
                text = { Text(reportLabel) },
                leadingIcon = { Icon(painter = painterResource(OpenHikesIcons.Flag), contentDescription = null) },
                onClick = {
                    isExpanded = false
                    onReport()
                },
                modifier = Modifier.testTag(PublishedHikeTestTags.COMMUNITY_REPORT_BUTTON)
            )
            DropdownMenuItem(
                text = { Text(blockLabel, color = MaterialTheme.colorScheme.error) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(OpenHikesIcons.VisibilityOff),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                onClick = {
                    isExpanded = false
                    isConfirmingBlock = true
                },
                modifier = Modifier.testTag(PublishedHikeTestTags.COMMUNITY_BLOCK_BUTTON)
            )
        }
    }
    if (isConfirmingBlock) {
        CommunityBlockConfirmDialog(
            authorName = authorName,
            blockMessage = blockMessage,
            onConfirm = {
                isConfirmingBlock = false
                onBlock()
            },
            onDismiss = { isConfirmingBlock = false }
        )
    }
}

/** Asks before a block, which hides everything [authorName] shared on this device. */
@Composable
private fun CommunityBlockConfirmDialog(
    authorName: String,
    blockMessage: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (authorName.isBlank()) {
                    stringResource(R.string.community_block_prompt_unnamed)
                } else {
                    stringResource(R.string.community_block_prompt_named, authorName)
                }
            )
        },
        text = { Text(blockMessage) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(PublishedHikeTestTags.COMMUNITY_BLOCK_CONFIRM)
            ) {
                Text(stringResource(R.string.community_block_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.community_block_cancel))
            }
        }
    )
}

/**
 * Shown when no mail app took the report: the whole report as text the hiker can select and send
 * from wherever they mail from.
 */
@Composable
internal fun CommunityReportFallbackDialog(reportText: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.community_report_no_mail_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(stringResource(R.string.community_report_no_mail_body))
                SelectionContainer {
                    Text(
                        text = reportText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .testTag(PublishedHikeTestTags.COMMUNITY_REPORT_FALLBACK)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.community_photo_close)) }
        }
    )
}

/**
 * Opens [report] in the hiker's mail app, addressed and filled in, for them to send. Answers false
 * when no app on the phone takes a `mailto:` address; nothing is sent either way until they send it.
 */
internal fun openCommunityReport(context: Context, report: CommunityReport): Boolean {
    val intent = Intent(Intent.ACTION_SENDTO, report.mailtoUri.toUri()).apply {
        putExtra(Intent.EXTRA_EMAIL, arrayOf(report.recipient))
        putExtra(Intent.EXTRA_SUBJECT, report.subject)
        putExtra(Intent.EXTRA_TEXT, report.body)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
