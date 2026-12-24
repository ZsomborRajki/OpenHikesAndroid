package app.openhikes.feature.trailmaker

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.ui.components.QuestionWindow
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val WarningMinWidth = 280.dp
private val WarningMaxWidth = 560.dp
private val WarningMargin = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
private val WarningPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp)
private val WarningSpacing = 12.dp
private val WarningButtonSpacing = 8.dp
private val WarningButtonRowSpacing = 4.dp
private val WarningTouchTarget = 48.dp

/**
 * Why a save stopped with the drawing still here: part of the line follows no mapped path. It is a
 * window of its own because it has to be in sight at every height of the sheet, and on the side
 * panel, where the route card that says it too can be out of sight. The title says the outcome,
 * since it is what TalkBack reads first. Back and a tap outside go back to the drawing.
 *
 * A [QuestionWindow] rather than an `AlertDialog`: at a large font in a low window the platform's
 * dialog width gives each button a row of its own, which left the words half a line.
 */
@Composable
internal fun TrailPathWarningDialog(snap: TrailLegSnap, onAction: (TrailMakerAction) -> Unit) {
    QuestionWindow(
        onDismissRequest = { onAction(TrailMakerAction.DismissPathWarning) },
        margin = WarningMargin
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
            modifier = Modifier
                .widthIn(min = WarningMinWidth, max = WarningMaxWidth)
                .fillMaxWidth()
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_DIALOG)
        ) {
            Column(
                modifier = Modifier.padding(WarningPadding),
                verticalArrangement = Arrangement.spacedBy(WarningSpacing)
            ) {
                PathWarningWords(
                    snap = snap,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                )
                PathWarningActions(isRetryable = snap.isRetryable, onAction = onAction)
            }
        }
    }
}

@Composable
private fun PathWarningWords(snap: TrailLegSnap, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(WarningSpacing)) {
        Text(
            text = stringResource(R.string.trail_path_warning_title),
            style = MaterialTheme.typography.headlineSmall,
            color = AlertDialogDefaults.titleContentColor
        )
        PathWarningText(stringResource(R.string.trail_path_warning_message))
        // The message has said this one already; the others say why, or what to look at.
        if (snap != TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)) {
            legNoticeText(snap)?.let { reason -> PathWarningText(reason) }
        }
    }
}

@Composable
private fun PathWarningText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = AlertDialogDefaults.textContentColor
    )
}

/**
 * Saving as drawn stands first, never last: the last place is where the name question's Save was a
 * moment ago, and a second tap meant for that one must not save a line the hiker was not told of.
 */
@Composable
private fun PathWarningActions(isRetryable: Boolean, onAction: (TrailMakerAction) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(WarningButtonSpacing, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(WarningButtonRowSpacing)
    ) {
        PathWarningButton(
            label = R.string.trail_path_warning_save_anyway,
            tag = OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SAVE,
            onClick = { onAction(TrailMakerAction.SaveWithoutPath) }
        )
        PathWarningButton(
            label = R.string.trail_path_warning_show_on_map,
            tag = OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SHOW,
            onClick = { onAction(TrailMakerAction.ShowLegsWithoutPath) }
        )
        if (isRetryable) {
            PathWarningButton(
                label = R.string.trail_draft_try_again,
                tag = OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_RETRY,
                onClick = { onAction(TrailMakerAction.RetryPathsAndSave) }
            )
        }
    }
}

@Composable
private fun PathWarningButton(@StringRes label: Int, tag: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .defaultMinSize(minHeight = WarningTouchTarget)
            .testTag(tag)
    ) {
        Text(text = stringResource(label))
    }
}
