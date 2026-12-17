package app.openhikes.feature.community

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DoneButtonMinHeight = 48.dp

/** How the nearby rows can be moved right now, handed to each row as one value. */
internal class RowReorder(
    val isReordering: Boolean,
    val canReorder: Boolean,
    val onEnterReorderMode: () -> Unit,
    val onMoveListing: (listingId: String, offset: Int) -> Unit
)

internal enum class HeaderReorderControl {
    NONE,
    REORDER,
    DONE;

    companion object {
        fun of(isReordering: Boolean, canReorder: Boolean): HeaderReorderControl = when {
            isReordering -> DONE
            canReorder -> REORDER
            else -> NONE
        }
    }
}

/**
 * The ways out of reorder mode besides *Done*: Back, and typing a title search, whose matches are
 * listed as found and cannot be moved.
 */
@Composable
internal fun ReorderModeExits(isReordering: Boolean, isFiltering: Boolean, onExit: () -> Unit) {
    BackHandler(enabled = isReordering && !isFiltering, onBack = onExit)
    LaunchedEffect(isFiltering) {
        if (isFiltering && isReordering) onExit()
    }
}

/** *Reorder List* at the end of the list's header, or *Done* while the move controls are out. */
@Composable
internal fun HeaderReorderAction(
    control: HeaderReorderControl,
    onEnterReorderMode: () -> Unit,
    onExitReorderMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (control) {
        HeaderReorderControl.REORDER -> IconButton(
            onClick = onEnterReorderMode,
            modifier = modifier.testTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.SwapVert),
                contentDescription = stringResource(R.string.community_reorder_action)
            )
        }
        HeaderReorderControl.DONE -> Button(
            onClick = onExitReorderMode,
            modifier = modifier
                .defaultMinSize(minHeight = DoneButtonMinHeight)
                .testTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Check),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.community_reorder_done))
        }
        HeaderReorderControl.NONE -> Unit
    }
}
