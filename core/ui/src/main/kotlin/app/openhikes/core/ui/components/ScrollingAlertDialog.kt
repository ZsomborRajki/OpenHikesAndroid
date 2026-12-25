package app.openhikes.core.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.nonInteractiveScrollbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Keeps Material's actions in sight. The icon and title scroll with the message because a title
 * alone can fill a landscape phone at large text. A permanent scrollbar signals more to read even
 * when a line ends exactly at the edge.
 */
@Composable
fun ScrollingAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState()
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        text = {
            Column(
                horizontalAlignment = if (icon == null) Alignment.Start else Alignment.CenterHorizontally,
                modifier = Modifier.scrollingDialogBody(scrollState)
            ) {
                if (icon != null) {
                    CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.iconContentColor) {
                        icon()
                    }
                }
                Column(
                    modifier = Modifier.padding(top = if (icon == null) 0.dp else 16.dp, bottom = 16.dp)
                        .semantics { heading() }
                ) {
                    CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.titleContentColor) {
                        ProvideTextStyle(MaterialTheme.typography.headlineSmall, title)
                    }
                }
                text()
            }
        }
    )
}

@Composable
fun Modifier.scrollingDialogBody(scroll: ScrollState = rememberScrollState()): Modifier {
    val scrollbar = scroll.scrollIndicatorState?.let { indicator ->
        Modifier.nonInteractiveScrollbar(
            state = indicator,
            orientation = Orientation.Vertical,
            thumbColor = MaterialTheme.colorScheme.outline,
            // At 28–30dp the default 90% is shorter than Material's minimum thumb and drawing throws.
            thumbMaxLengthFraction = 1f,
            isFadeEnabled = false,
            crossAxisTrackInset = (-12).dp
        )
    } ?: Modifier
    return then(scrollbar).verticalScroll(scroll)
}
