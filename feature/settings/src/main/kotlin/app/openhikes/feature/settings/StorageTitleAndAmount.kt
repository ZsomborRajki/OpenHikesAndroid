package app.openhikes.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val TitleAmountSpacing = 8.dp

/** The amount goes under the title where the title’s longest word leaves it no room, as at large text. */
@Composable
internal fun RowScope.StorageTitleAndAmount(title: String, amount: @Composable () -> Unit) {
    val style = MaterialTheme.typography.titleMedium
    FlowRow(
        modifier = Modifier.weight(1f),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TitleAmountSpacing)
    ) {
        Text(
            text = title,
            style = style,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .widthIn(min = hyphenatedWordWidth(title, style))
        )
        amount()
    }
}

/**
 * The width of the widest hyphenated word in [text], zero without one. The least width a text
 * reports for itself ends a line after a hyphen, but Android does not, and breaks inside the word.
 */
@Composable
private fun hyphenatedWordWidth(text: String, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val widest = text.split(' ').filter { '-' in it }.maxOfOrNull { measurer.measure(it, style).size.width } ?: 0
    return with(LocalDensity.current) { widest.toDp() }
}
