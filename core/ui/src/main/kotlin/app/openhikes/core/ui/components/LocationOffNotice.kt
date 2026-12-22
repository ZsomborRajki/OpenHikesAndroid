package app.openhikes.core.ui.components

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val LocationOffCornerRadius = 16.dp
private val LocationOffTouchTargetMinSize = 48.dp

/** Android's Location page, with the switch for the whole phone; not the app's own permission page. */
fun locationSettingsIntent(): Intent =
    Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

private fun Context.openLocationSettings() {
    runCatching { startActivity(locationSettingsIntent()) }
}

/**
 * Tells the hiker that their recording or walk waits because Location is off on the phone, that it
 * goes on by itself, and offers the switch. TalkBack announces it politely when it appears. The
 * screen's own status line names the state.
 */
@Composable
fun LocationOffNotice(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(LocationOffCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 2.dp)) {
            Text(
                text = stringResource(R.string.location_off_body),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .testTag(OpenHikesTestTags.LOCATION_OFF_NOTICE)
            )
            TextButton(
                onClick = { context.openLocationSettings() },
                modifier = Modifier
                    .align(Alignment.End)
                    .defaultMinSize(minHeight = LocationOffTouchTargetMinSize)
                    .testTag(OpenHikesTestTags.LOCATION_OFF_TURN_ON)
            ) {
                Text(
                    text = stringResource(R.string.location_off_turn_on),
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
    }
}
