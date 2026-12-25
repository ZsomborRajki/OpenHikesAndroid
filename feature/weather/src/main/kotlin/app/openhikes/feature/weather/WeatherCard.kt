package app.openhikes.feature.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.WeatherIcon

internal val WeatherContentPadding = 16.dp
internal val WeatherCardSpacing = 12.dp
internal val WeatherTouchTarget = 48.dp
private val CardCornerRadius = 16.dp
private val CardLineSpacing = 4.dp
private const val NO_ICON = "\u2014"

/** One of the forecast sheet's flat, tinted cards. */
@Composable
internal fun WeatherCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentPadding: PaddingValues = PaddingValues(WeatherContentPadding),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(CardCornerRadius),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(CardLineSpacing),
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

/** The sky's icon, or a dash where the forecast has none. The words beside it say what it means. */
@Composable
internal fun WeatherGlyph(icon: WeatherIcon?, size: Dp, modifier: Modifier = Modifier) {
    if (icon != null) {
        Icon(
            painter = painterResource(WeatherPresentationMapper.iconRes(icon)),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.size(size)
        )
    } else {
        Box(contentAlignment = Alignment.Center, modifier = modifier.size(size)) {
            Text(
                text = NO_ICON,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
