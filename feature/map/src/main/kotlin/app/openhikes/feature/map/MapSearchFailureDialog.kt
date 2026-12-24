package app.openhikes.feature.map

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val DismissTouchTarget = 48.dp

/**
 * Material 3 alert surfaced when an explicit map place search fails or finds no matching place.
 */
@Composable
fun MapSearchFailureDialog(failure: MapSearchFailure, onDismiss: () -> Unit) {
    val (titleRes, bodyRes) = when (failure.reason) {
        MapSearchFailureReason.NO_RESULTS ->
            R.string.map_search_error_no_results_title to R.string.map_search_error_no_results_body
        MapSearchFailureReason.OFFLINE ->
            R.string.map_search_error_failed_title to R.string.map_search_error_offline_body
        MapSearchFailureReason.DATA_SAVER ->
            R.string.map_search_error_failed_title to CoreUiR.string.place_search_data_saver
        MapSearchFailureReason.THROTTLED ->
            R.string.map_search_error_failed_title to R.string.map_search_error_throttled_body
        MapSearchFailureReason.UNAVAILABLE ->
            R.string.map_search_error_failed_title to R.string.map_search_error_unavailable_body
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(OpenHikesTestTags.MAP_SEARCH_ERROR_DIALOG),
        title = { Text(text = stringResource(titleRes)) },
        text = { Text(text = stringResource(bodyRes)) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = DismissTouchTarget, minHeight = DismissTouchTarget)
                    .testTag(OpenHikesTestTags.MAP_SEARCH_ERROR_DISMISS)
            ) {
                Text(text = stringResource(R.string.map_search_error_dismiss))
            }
        }
    )
}
