package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.LibraryStorageTestTags

/**
 * Says that this launch could not open the saved hikes, and that they are still there. It stands
 * wherever a screen would otherwise call a hike gone, or the library empty, because the stand-in such
 * a launch runs on lacks it: one wording for all of them. The caller asks `LibraryStorage`.
 */
@Composable
fun LibraryUnavailableNotice(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag(LibraryStorageTestTags.LIBRARY_UNAVAILABLE_NOTICE)
    ) {
        Text(
            text = stringResource(R.string.library_unavailable_notice),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(NoticePadding)
        )
    }
}

private val NoticeCornerRadius = 16.dp
private val NoticePadding = 16.dp
