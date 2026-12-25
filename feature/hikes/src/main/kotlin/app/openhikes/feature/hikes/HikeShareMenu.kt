package app.openhikes.feature.hikes

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.ui.components.NeutralButton
import app.openhikes.core.ui.components.displayName
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ShareTouchTargetMin = 48.dp
private val PreparingIndicatorStroke = 2.dp

/**
 * *Share*: a link to the hike on openhikes.app, and the files the hike leaves OpenHikes as, each
 * named for what it sends. The GPX file goes to another app through Android's share sheet or is
 * saved to Files; a hike with photographs offers the same two for the archive that carries them
 * too.
 *
 * Two files rather than one, because the share sheet offers an app a file only when the app opens
 * that kind: a `.gpx` reaches every mapping app on the phone, and a `.zip` reaches none of them.
 * While a file is being written the button turns into a spinner, and a second tap waits for it.
 *
 * A hike that has been walked offers *Share Picture* too: its latest walk's figures and line over a
 * photograph or the map, arranged before it is sent. It is on the walk's own summary as well, three
 * screens down; a hiker looking to share what they just walked looks under *Share*.
 */
@Composable
internal fun HikeShareMenuButton(
    hasPhotos: Boolean,
    isPreparing: Boolean,
    onShareAction: (HikeShareAction) -> Unit,
    modifier: Modifier = Modifier,
    canSharePicture: Boolean = false,
    onSharePicture: () -> Unit = {},
    canShareLink: Boolean = false,
    link: HikeLinkControl = HikeLinkControl.None
) {
    var menuExpanded by rememberSaveable { mutableStateOf(false) }
    val linkState by link.state.collectAsStateWithLifecycle()
    HikeLinkStageEffects(stage = linkState.stage, actions = link.actions)
    val select: (HikeShareAction) -> Unit = { action ->
        menuExpanded = false
        onShareAction(action)
    }
    Box(modifier = modifier) {
        HikeShareButton(
            preparing = when {
                linkState.stage == HikeLinkStage.Stopping -> R.string.hike_link_stopping
                linkState.stage.isBusy -> R.string.hike_link_creating
                isPreparing -> R.string.hike_detail_share_preparing
                else -> null
            },
            onClick = { menuExpanded = true }
        )
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false }
        ) {
            HikeLinkMenuItems(
                canShare = linkState.isOffered && canShareLink,
                canStop = linkState.hasLink,
                actions = link.actions,
                onSelect = { menuExpanded = false }
            )
            HikeFileMenuItems(hasPhotos = hasPhotos, onSelect = select)
            if (canSharePicture) {
                HorizontalDivider()
                ShareMenuItem(
                    label = R.string.hike_detail_share_picture,
                    icon = OpenHikesIcons.Photo,
                    testTag = OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON,
                    onClick = {
                        menuExpanded = false
                        onSharePicture()
                    }
                )
            }
        }
    }
}

/** The files the hike leaves OpenHikes as, each to share or to save. */
@Composable
private fun ColumnScope.HikeFileMenuItems(hasPhotos: Boolean, onSelect: (HikeShareAction) -> Unit) {
    ShareMenuItem(
        label = R.string.hike_detail_share_gpx,
        icon = OpenHikesIcons.Share,
        testTag = OpenHikesTestTags.HIKE_SHARE_GPX_BUTTON,
        onClick = { onSelect(HikeShareAction.Share(HikeExportFormat.GPX)) }
    )
    ShareMenuItem(
        label = R.string.hike_detail_save_gpx,
        icon = OpenHikesIcons.Download,
        testTag = OpenHikesTestTags.HIKE_EXPORT_GPX_BUTTON,
        onClick = { onSelect(HikeShareAction.SaveToFiles(HikeExportFormat.GPX)) }
    )
    if (hasPhotos) {
        HorizontalDivider()
        ShareMenuItem(
            label = R.string.hike_detail_share_with_photos,
            icon = OpenHikesIcons.Share,
            testTag = OpenHikesTestTags.HIKE_SHARE_ARCHIVE_BUTTON,
            onClick = { onSelect(HikeShareAction.Share(HikeExportFormat.PHOTO_ARCHIVE)) }
        )
        ShareMenuItem(
            label = R.string.hike_detail_save_with_photos,
            icon = OpenHikesIcons.Download,
            testTag = OpenHikesTestTags.HIKE_SAVE_ARCHIVE_BUTTON,
            onClick = { onSelect(HikeShareAction.SaveToFiles(HikeExportFormat.PHOTO_ARCHIVE)) }
        )
    }
}

/** *Share Link*, which says who can open one, and *Stop Sharing Link* once the hike has one. */
@Composable
private fun ColumnScope.HikeLinkMenuItems(
    canShare: Boolean,
    canStop: Boolean,
    actions: HikeLinkActions,
    onSelect: () -> Unit
) {
    val context = LocalContext.current
    if (canShare) {
        ShareMenuItem(
            label = R.string.hike_link_share,
            icon = OpenHikesIcons.Share,
            testTag = OpenHikesTestTags.HIKE_SHARE_LINK_BUTTON,
            onClick = {
                onSelect()
                actions.share { place -> place.displayName(context) }
            },
            note = R.string.hike_link_share_note
        )
    }
    if (canStop) {
        ShareMenuItem(
            label = R.string.hike_link_stop,
            icon = OpenHikesIcons.Close,
            testTag = OpenHikesTestTags.HIKE_STOP_LINK_BUTTON,
            onClick = {
                onSelect()
                actions.askToStop()
            }
        )
    }
    if (canShare || canStop) HorizontalDivider()
}

/** @param preparing What the button is busy with, read out by TalkBack, or `null` when it is not. */
@Composable
private fun HikeShareButton(@StringRes preparing: Int?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val isPreparing = preparing != null
    val preparingDescription = preparing?.let { stringResource(it) }.orEmpty()
    NeutralButton(
        onClick = onClick,
        enabled = !isPreparing,
        modifier = modifier
            .fillMaxWidth()
            .semantics { if (isPreparing) stateDescription = preparingDescription }
            .testTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON)
    ) {
        if (isPreparing) {
            CircularProgressIndicator(
                strokeWidth = PreparingIndicatorStroke,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
        } else {
            Icon(
                painter = painterResource(OpenHikesIcons.Share),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
        }
        Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
        Text(text = stringResource(R.string.hike_detail_share), textAlign = TextAlign.Center)
    }
}

@Composable
private fun ShareMenuItem(
    @StringRes label: Int,
    @DrawableRes icon: Int,
    testTag: String,
    onClick: () -> Unit,
    @StringRes note: Int? = null
) {
    DropdownMenuItem(
        text = {
            Column {
                Text(text = stringResource(label))
                note?.let {
                    Text(
                        text = stringResource(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        leadingIcon = { Icon(painter = painterResource(icon), contentDescription = null) },
        onClick = onClick,
        modifier = Modifier.testTag(testTag)
    )
}

/**
 * Confirmation shown when *Save Hike with Photos to Files* or *Share Hike with Photos* finds
 * unavailable originals on disk: explains how many are missing and lets the hiker cancel or
 * explicitly keep the available photographs, or switch to standalone GPX when none are on device.
 */
@Composable
internal fun HikeArchivePhotosPromptDialog(
    prompt: HikeArchivePhotosPrompt,
    onAction: (HikeArchivePromptAction) -> Unit
) {
    val availability = prompt.availability
    val title = if (prompt.isPartial) {
        stringResource(R.string.hike_archive_partial_dialog_title)
    } else {
        stringResource(R.string.hike_archive_no_photos_dialog_title)
    }
    val body = if (prompt.isPartial) {
        pluralStringResource(
            R.plurals.hike_archive_partial_dialog_body,
            availability.missingCount,
            availability.missingCount
        )
    } else {
        when (prompt.target) {
            HikeArchiveExportTarget.SAVE_TO_FILES -> stringResource(R.string.hike_archive_no_photos_save_body)
            HikeArchiveExportTarget.SHARE -> stringResource(R.string.hike_archive_no_photos_share_body)
        }
    }
    val confirmLabel = if (prompt.isPartial) {
        val pluralRes = when (prompt.target) {
            HikeArchiveExportTarget.SAVE_TO_FILES -> R.plurals.hike_archive_partial_save_confirm
            HikeArchiveExportTarget.SHARE -> R.plurals.hike_archive_partial_share_confirm
        }
        pluralStringResource(pluralRes, availability.includedCount, availability.includedCount)
    } else {
        when (prompt.target) {
            HikeArchiveExportTarget.SAVE_TO_FILES -> stringResource(R.string.hike_detail_save_gpx)
            HikeArchiveExportTarget.SHARE -> stringResource(R.string.hike_detail_share_gpx)
        }
    }

    AlertDialog(
        onDismissRequest = { onAction(HikeArchivePromptAction.Dismiss) },
        modifier = Modifier.testTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_DIALOG),
        title = { Text(text = title) },
        text = { Text(text = body) },
        confirmButton = {
            TextButton(
                onClick = { onAction(HikeArchivePromptAction.Confirm) },
                modifier = Modifier
                    .defaultMinSize(minHeight = ShareTouchTargetMin)
                    .testTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CONFIRM_BUTTON)
            ) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = { onAction(HikeArchivePromptAction.Dismiss) },
                modifier = Modifier
                    .defaultMinSize(minHeight = ShareTouchTargetMin)
                    .testTag(OpenHikesTestTags.HIKE_ARCHIVE_PHOTOS_CANCEL_BUTTON)
            ) {
                Text(text = stringResource(R.string.hikes_delete_cancel))
            }
        }
    )
}
