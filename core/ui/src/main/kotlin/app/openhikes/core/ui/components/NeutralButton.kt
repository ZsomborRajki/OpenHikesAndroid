package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.designsystem.theme.neutralFillOn

/**
 * The quietest painted button, for the action beside or below a filled or tonal one: a neutral fill
 * where Material would draw an outline, as Google Maps does. Like every painted button in a sheet it
 * is a 40dp pill in a 48dp touch target, so callers set no minimum height of their own.
 *
 * The fill is mixed from [ground], the color the button stands on, because no one container role
 * shows well on a sheet, a card, and a colored banner. A caller on any but the sheet passes its color.
 */
@Composable
fun NeutralButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    ground: Color = MaterialTheme.colorScheme.mapSheetSurface,
    content: @Composable RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.neutralFillOn(ground),
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        content = content
    )
}
