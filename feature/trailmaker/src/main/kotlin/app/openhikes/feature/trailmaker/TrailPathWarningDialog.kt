package app.openhikes.feature.trailmaker

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.ui.components.QuestionWindow
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val WarningMinWidth = 280.dp
private val WarningMaxWidth = 560.dp
private val WarningMargin = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
private val WarningPaddingVertical = 16.dp
private val WarningWordsPadding = PaddingValues(horizontal = 24.dp)

/** A text button's label starts 12dp into it: this puts *Save Anyway*'s right under the words. */
private val WarningActionsStart = 12.dp
private val WarningActionsEnd = 24.dp
private val WarningSpacing = 12.dp
private val WarningButtonSpacing = 8.dp
private val WarningButtonRowSpacing = 4.dp
private val WarningTouchTarget = 48.dp

/** A pill for one line of label; Material's own would cut the corners of a label of many. */
private val WarningButtonShape = RoundedCornerShape(24.dp)

/**
 * Why a save stopped with the drawing still here: part of the line follows no mapped path. It is a
 * window of its own because it has to be in sight at every height of the sheet, and on the side
 * panel, where the route card that says it too can be out of sight. The title says the outcome,
 * since it is what TalkBack reads first. Back and a tap outside go back to the drawing.
 *
 * A [QuestionWindow] rather than an `AlertDialog`: at a large font in a low window the platform's
 * dialog width gives each button a row of its own, which left the words half a line.
 *
 * [nameSaveStart] is where the Save of the name question started, from the middle of the window; see
 * [PathWarningActions].
 */
@Composable
internal fun TrailPathWarningDialog(snap: TrailLegSnap, nameSaveStart: Dp, onAction: (TrailMakerAction) -> Unit) {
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
            // The buttons scroll with the words: in the shortest windows neither has room without them.
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = WarningPaddingVertical),
                verticalArrangement = Arrangement.spacedBy(WarningSpacing)
            ) {
                PathWarningWords(snap)
                PathWarningActions(
                    isRetryable = snap.isRetryable,
                    nameSaveStart = nameSaveStart,
                    onAction = onAction
                )
            }
        }
    }
}

@Composable
private fun PathWarningWords(snap: TrailLegSnap) {
    Column(
        modifier = Modifier.padding(WarningWordsPadding),
        verticalArrangement = Arrangement.spacedBy(WarningSpacing)
    ) {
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
 * *Save Anyway* ends before the place where the Save of the name question started, or in the middle
 * when that is nearer: the name question closed a moment ago, and a second tap meant for its Save
 * must not save a line the hiker was not told of. They are kept apart side to side because the
 * keyboard lifts the name question and not this window, so their heights say nothing. Both cards
 * stand in the middle of the window, so [nameSaveStart] counts from the middle of this one too.
 */
@Composable
private fun PathWarningActions(isRetryable: Boolean, nameSaveStart: Dp, onAction: (TrailMakerAction) -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val split = maxWidth / 2 + nameSaveStart.coerceAtMost(0.dp)
        Row(
            modifier = Modifier.padding(start = WarningActionsStart, end = WarningActionsEnd),
            horizontalArrangement = Arrangement.spacedBy(WarningButtonSpacing)
        ) {
            Box(modifier = Modifier.width(split - WarningActionsStart - WarningButtonSpacing)) {
                PathWarningButton(
                    label = R.string.trail_path_warning_save_anyway,
                    tag = OpenHikesTestTags.TRAIL_DRAFT_PATH_WARNING_SAVE,
                    onClick = { onAction(TrailMakerAction.SaveWithoutPath) }
                )
            }
            PathWarningOtherActions(
                isRetryable = isRetryable,
                onAction = onAction,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PathWarningOtherActions(
    isRetryable: Boolean,
    onAction: (TrailMakerAction) -> Unit,
    modifier: Modifier = Modifier
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(WarningButtonSpacing, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(WarningButtonRowSpacing)
    ) {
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
        shape = WarningButtonShape,
        modifier = Modifier
            .defaultMinSize(minHeight = WarningTouchTarget)
            .testTag(tag)
    ) {
        Text(
            text = stringResource(label),
            style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading, hyphens = Hyphens.Auto)
        )
    }
}
