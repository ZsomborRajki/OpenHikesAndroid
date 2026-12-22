package app.openhikes.feature.community

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DismissTouchTarget = 48.dp

/**
 * Says that a community trail could not be saved after the hiker left its preview, which would
 * have said it: in a dialog, as a GPX file that could not be imported is, because they may be on any
 * screen by then. Each failure has a dialog of its own, until it is dismissed.
 */
@Composable
fun CommunitySaveFailureHost(saver: CommunityTrailSaver) {
    val failures by saver.failures.collectAsStateWithLifecycle()
    val failure = failures.firstOrNull() ?: return
    key(failure.token) {
        CommunitySaveFailureDialog(
            trailTitle = failure.title,
            onDismiss = { saver.onFailureDismissed(failure.token) }
        )
    }
}

/** Names the trail in its title, since the screen beneath may be about another hike. */
@Composable
internal fun CommunitySaveFailureDialog(trailTitle: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.COMMUNITY_SAVE_FAILURE_DIALOG),
        title = { Text(text = trailTitle) },
        text = { Text(text = stringResource(R.string.community_preview_import_failed)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = DismissTouchTarget, minHeight = DismissTouchTarget)
                    .testTag(OpenHikesTestTags.COMMUNITY_SAVE_FAILURE_DISMISS)
            ) {
                Text(text = stringResource(R.string.community_save_failed_dismiss))
            }
        }
    )
}
