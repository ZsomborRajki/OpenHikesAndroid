package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R

private val MoveButtonMinSize = 48.dp

/**
 * The menu a long press on a list row opens to offer reordering, shared by every list a hiker can
 * arrange by hand so they all make the same offer in the same place. A row whose menu offers more
 * builds its own around [RowReorderMenuItem].
 */
@Composable
fun RowReorderMenu(
    expanded: Boolean,
    label: String,
    onDismiss: () -> Unit,
    onReorder: () -> Unit,
    modifier: Modifier = Modifier
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = modifier
    ) {
        RowReorderMenuItem(label = label, onClick = onReorder)
    }
}

/**
 * The reorder offer itself, for a row whose long-press menu holds more than reordering, so the
 * offer reads and looks the same in every list.
 */
@Composable
fun RowReorderMenuItem(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    DropdownMenuItem(
        text = { Text(text = label) },
        leadingIcon = {
            Icon(
                painter = painterResource(OpenHikesIcons.SwapVert),
                contentDescription = null
            )
        },
        onClick = onClick,
        modifier = modifier
    )
}

/**
 * Move up and Move down buttons at the trailing edge of a row being reordered, each a 48 dp target
 * naming the row it moves. A button whose move would run off the list is disabled, not hidden, so
 * the rows keep one shape.
 */
@Suppress("LongParameterList")
@Composable
fun RowMoveButtons(
    title: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    moveUpTestTag: String,
    moveDownTestTag: String,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.padding(end = 4.dp)
    ) {
        IconButton(
            onClick = onMoveUp,
            enabled = canMoveUp,
            modifier = Modifier
                .defaultMinSize(minWidth = MoveButtonMinSize, minHeight = MoveButtonMinSize)
                .testTag(moveUpTestTag)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ArrowUpward),
                contentDescription = stringResource(R.string.hike_row_move_up_description, title)
            )
        }
        IconButton(
            onClick = onMoveDown,
            enabled = canMoveDown,
            modifier = Modifier
                .defaultMinSize(minWidth = MoveButtonMinSize, minHeight = MoveButtonMinSize)
                .testTag(moveDownTestTag)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ArrowDownward),
                contentDescription = stringResource(R.string.hike_row_move_down_description, title)
            )
        }
    }
}

/**
 * The same moves as [RowMoveButtons], as accessibility actions on the row itself, so TalkBack and
 * Switch Access move a row from the row without hunting for its buttons. Only the moves that stay
 * inside the list are offered.
 */
@Suppress("LongParameterList")
fun rowMoveAccessibilityActions(
    moveUpLabel: String,
    moveDownLabel: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit
): List<CustomAccessibilityAction> = buildList {
    if (canMoveUp) {
        add(
            CustomAccessibilityAction(moveUpLabel) {
                onMoveUp()
                true
            }
        )
    }
    if (canMoveDown) {
        add(
            CustomAccessibilityAction(moveDownLabel) {
                onMoveDown()
                true
            }
        )
    }
}
