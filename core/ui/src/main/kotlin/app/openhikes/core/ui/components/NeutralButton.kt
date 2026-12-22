package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import app.openhikes.core.designsystem.theme.mapSheetSurface

/** How far the fill leans from its ground to the text color: what Google Maps's dark one measures. */
private const val NEUTRAL_FILL_ALPHA = 0.14f

/**
 * The quietest painted button, for the action beside or below a filled or tonal one: a neutral fill
 * where Material would draw an outline, as Google Maps does. Like every painted button in a sheet it
 * is a 40dp pill in a 48dp touch target, so callers set no minimum height of their own.
 *
 * The fill is mixed from [ground], the color the button stands on, because no one container role
 * shows on both a sheet and a card in the light theme. A caller on a card or in a dialog passes its
 * color. The mix is opaque, so it draws the same wherever it is rendered.
 */
@Composable
fun NeutralButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    ground: Color = MaterialTheme.colorScheme.mapSheetSurface,
    content: @Composable RowScope.() -> Unit
) {
    val contentColor = MaterialTheme.colorScheme.onSurface
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = contentColor.copy(alpha = NEUTRAL_FILL_ALPHA).compositeOver(ground),
            contentColor = contentColor
        ),
        content = content
    )
}
