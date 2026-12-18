package app.openhikes.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.BlockedHiker
import app.openhikes.core.ui.testing.PublishedHikeTestTags
import java.text.DateFormat
import java.util.Date

private val BlockedRowMinHeight = 56.dp
private val BlockedRowHorizontalPadding = 16.dp
private val BlockedRowVerticalPadding = 8.dp
private val BlockedTouchTarget = 48.dp

/**
 * The hikers blocked on this device, newest first, each with Unblock, and Unblock Everyone behind a
 * question, as the iOS app's Blocked list. Shown only while someone is blocked; its footer says the
 * block is this device's alone and that taking something down needs a report.
 */
@Composable
internal fun SettingsBlockedSection(
    hikers: List<BlockedHiker>,
    onUnblock: (String) -> Unit,
    onUnblockEveryone: () -> Unit
) {
    var isConfirmingAll by rememberSaveable { mutableStateOf(false) }
    SettingsSection(
        title = stringResource(R.string.settings_blocked_title),
        footer = stringResource(R.string.settings_blocked_footer)
    ) {
        Column(modifier = Modifier.testTag(PublishedHikeTestTags.SETTINGS_BLOCKED_SECTION)) {
            hikers.forEachIndexed { index, hiker ->
                if (index > 0) SectionDivider()
                BlockedHikerRow(hiker = hiker, onUnblock = { onUnblock(hiker.authorId) })
            }
            SectionDivider()
            val everyone = stringResource(R.string.settings_unblock_everyone)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = BlockedRowMinHeight)
                    .clickable(role = Role.Button, onClick = { isConfirmingAll = true })
                    .padding(horizontal = BlockedRowHorizontalPadding, vertical = BlockedRowVerticalPadding)
                    .testTag(PublishedHikeTestTags.SETTINGS_UNBLOCK_EVERYONE)
            ) {
                Text(
                    text = everyone,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
    if (isConfirmingAll) {
        AlertDialog(
            onDismissRequest = { isConfirmingAll = false },
            title = { Text(stringResource(R.string.settings_unblock_everyone_prompt)) },
            text = { Text(stringResource(R.string.settings_unblock_everyone_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        isConfirmingAll = false
                        onUnblockEveryone()
                    },
                    modifier = Modifier.testTag(PublishedHikeTestTags.SETTINGS_UNBLOCK_EVERYONE_CONFIRM)
                ) {
                    Text(stringResource(R.string.settings_unblock_everyone), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { isConfirmingAll = false }) {
                    Text(stringResource(R.string.settings_unblock_cancel))
                }
            }
        )
    }
}

@Composable
private fun BlockedHikerRow(hiker: BlockedHiker, onUnblock: () -> Unit) {
    val name = hiker.name.trim().ifEmpty { stringResource(R.string.settings_blocked_unnamed) }
    val day = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(hiker.blockedAtEpochMillis))
    val blockedOn = stringResource(R.string.settings_blocked_on, day)
    val unblockLabel = stringResource(R.string.settings_unblock_named, name)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = BlockedRowMinHeight)
            .padding(horizontal = BlockedRowHorizontalPadding, vertical = BlockedRowVerticalPadding)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {}
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = blockedOn,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(
            onClick = onUnblock,
            modifier = Modifier
                .defaultMinSize(minHeight = BlockedTouchTarget)
                .semantics { contentDescription = unblockLabel }
                .testTag(PublishedHikeTestTags.settingsUnblockHiker(hiker.authorId))
        ) {
            Text(stringResource(R.string.settings_unblock))
        }
    }
}
