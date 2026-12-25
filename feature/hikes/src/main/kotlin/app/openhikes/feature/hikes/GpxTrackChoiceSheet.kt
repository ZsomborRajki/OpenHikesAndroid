package app.openhikes.feature.hikes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GpxTrackOption
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ContentPadding = 24.dp
private val SectionSpacing = 12.dp
private val RowMinHeight = 56.dp
private val RowPaddingVertical = 8.dp
private val RowItemGap = 12.dp
private val ActionGap = 8.dp
private val TouchTargetMinSize = 48.dp

/**
 * Asks which tracks of a GPX file holding several become hikes, every one ticked at first.
 *
 * A modal sheet rather than a pushed route: nothing has been imported yet, and the hiker's answer
 * is what lets the import go on. Swiping it away or pressing Back is the same as Cancel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GpxTrackChoiceSheet(
    state: GpxTrackChoiceState,
    distanceUnit: DistanceUnit,
    onToggleTrack: (Int) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onCancel,
        // Hidden first, so the sheet slides up; skip half height to leave room for the list.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        modifier = Modifier.testTag(OpenHikesTestTags.GPX_TRACK_CHOICE_SHEET)
    ) {
        GpxTrackChoiceContent(
            state = state,
            distanceUnit = distanceUnit,
            onToggleTrack = onToggleTrack,
            onConfirm = onConfirm,
            onCancel = onCancel
        )
    }
}

/**
 * The track choice's contents, stateless, for the sheet, previews, and screenshots.
 */
@Composable
internal fun GpxTrackChoiceContent(
    state: GpxTrackChoiceState,
    distanceUnit: DistanceUnit,
    onToggleTrack: (Int) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false)
        ) {
            item(key = "header") {
                GpxTrackChoiceHeader(fileName = state.question.fileName)
                Spacer(modifier = Modifier.height(SectionSpacing))
            }
            items(state.question.tracks, key = { it.index }) { option ->
                GpxTrackOptionRow(
                    option = option,
                    isChosen = option.index in state.chosen,
                    distanceUnit = distanceUnit,
                    onToggle = { onToggleTrack(option.index) }
                )
            }
            item(key = "notes") {
                Spacer(modifier = Modifier.height(SectionSpacing))
                LeftOutNote(
                    waypointsOffTrack = state.question.waypointsOffTrack,
                    placesPastLimit = state.placesPastLimit,
                    photoMarkersPastLimit = state.photoMarkersPastLimit
                )
            }
        }
        GpxTrackChoiceActions(chosenCount = state.chosen.size, onConfirm = onConfirm, onCancel = onCancel)
    }
}

@Composable
private fun GpxTrackChoiceHeader(fileName: String?) {
    Column(modifier = Modifier.padding(horizontal = ContentPadding)) {
        Text(
            text = stringResource(R.string.hikes_track_choice_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        fileName?.let { name ->
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.height(SectionSpacing))
        Text(
            text = stringResource(R.string.hikes_track_choice_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GpxTrackChoiceActions(chosenCount: Int, onConfirm: () -> Unit, onCancel: () -> Unit) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ContentPadding, vertical = SectionSpacing),
        horizontalArrangement = Arrangement.spacedBy(ActionGap, Alignment.End),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = onCancel,
            modifier = Modifier
                .defaultMinSize(minHeight = TouchTargetMinSize)
                .testTag(OpenHikesTestTags.GPX_TRACK_CHOICE_CANCEL)
        ) {
            Text(text = stringResource(R.string.hikes_track_choice_cancel))
        }
        Button(
            onClick = onConfirm,
            enabled = chosenCount > 0,
            modifier = Modifier.testTag(OpenHikesTestTags.GPX_TRACK_CHOICE_IMPORT)
        ) {
            Text(text = pluralStringResource(R.plurals.hikes_track_choice_import, chosenCount, chosenCount))
        }
    }
}

/**
 * One track: its title, length, point count, and start date, ticked or not. The row is the
 * checkbox, so TalkBack reads it as one control.
 */
@Composable
private fun GpxTrackOptionRow(
    option: GpxTrackOption,
    isChosen: Boolean,
    distanceUnit: DistanceUnit,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .toggleable(value = isChosen, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = ContentPadding, vertical = RowPaddingVertical)
            .testTag(OpenHikesTestTags.gpxTrackOption(option.index)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowItemGap)
    ) {
        Checkbox(checked = isChosen, onCheckedChange = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = option.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = trackDetail(option, distanceUnit),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun trackDetail(option: GpxTrackOption, distanceUnit: DistanceUnit): String {
    val length = HikeMetricsFormatter.formatDistance(option.distanceMeters, distanceUnit)
    val points = pluralStringResource(
        R.plurals.hikes_track_choice_points,
        option.pointCount,
        HikeMetricsFormatter.formatCount(option.pointCount)
    )
    val start = option.startTimeEpochMillis
    return if (start == null) {
        stringResource(R.string.hikes_track_choice_detail, length, points)
    } else {
        stringResource(R.string.hikes_track_choice_detail_dated, length, points, HikeMetricsFormatter.formatDate(start))
    }
}

/**
 * What the import will leave out of the ticked tracks, said before anything lands: waypoints on no
 * track first, then places past their cap, then photo markers past theirs. Nothing when there is
 * nothing to say. Said here only, so the import's outcome never says it again ([GpxImportReport]).
 */
@Composable
private fun LeftOutNote(waypointsOffTrack: Int, placesPastLimit: Int, photoMarkersPastLimit: Int) {
    val sentences = buildList {
        if (waypointsOffTrack > 0) {
            add(pluralStringResource(R.plurals.hikes_track_choice_off_track, waypointsOffTrack, waypointsOffTrack))
        }
        if (placesPastLimit > 0) {
            add(pluralStringResource(R.plurals.hikes_track_choice_past_limit, placesPastLimit, placesPastLimit))
        }
        if (photoMarkersPastLimit > 0) {
            add(
                pluralStringResource(
                    R.plurals.hikes_track_choice_photo_markers_past_limit,
                    photoMarkersPastLimit,
                    photoMarkersPastLimit
                )
            )
        }
    }
    if (sentences.isNotEmpty()) {
        Text(
            text = sentences.joinToString(separator = " "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = ContentPadding)
                .testTag(OpenHikesTestTags.GPX_TRACK_CHOICE_NOTE)
        )
    }
}
