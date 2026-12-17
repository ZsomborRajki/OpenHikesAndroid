package app.openhikes.feature.weather

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherSky
import app.openhikes.core.model.WeatherTint
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.format.uppercaseForLabel

internal val WeatherCardCornerRadius = 22.dp
internal val WeatherCardSpacing = 12.dp
internal val WeatherCardPadding = 16.dp
internal val WeatherCardHeadingSpacing = 10.dp
internal val WeatherRowVerticalPadding = 11.dp
internal val WeatherReadableMaxWidth = 560.dp
internal val WeatherTouchTarget = 48.dp
internal const val WEATHER_LARGE_FONT_SCALE = 1.5f
private val WeatherRuleHeight = 0.75.dp
private val WeatherHeadingIconSize = 15.dp
private val WeatherHeadingGap = 6.dp
private val WeatherGlyphIconSize = 22.dp
private const val WEATHER_RULE_ALPHA = 0.16f

@Immutable
internal data class WeatherSkyPalette(
    val zenith: Color,
    val horizon: Color,
    val panelSurface: Color,
    val primaryText: Color = Color.White,
    val quietText: Color = Color.White.copy(alpha = WeatherSky.QUIET_TEXT_OPACITY.toFloat()),
    val rainChanceTint: Color = WeatherTint.fromHex(WeatherSky.RAIN_CHANCE_TINT_HEX).toComposeColor(Color.Cyan),
    val ruleColor: Color = Color.White.copy(alpha = WEATHER_RULE_ALPHA)
)

internal fun WeatherTint?.toComposeColor(fallback: Color = Color.White): Color =
    if (this != null) Color(toArgbInt()) else fallback

internal fun WeatherSky.toPalette(): WeatherSkyPalette {
    val bg = backdrop
    val p = panel
    val panelBase = WeatherTint.fromHex(p.tintHex).toComposeColor(Color.Black)
    return WeatherSkyPalette(
        zenith = WeatherTint.fromHex(bg.zenithHex).toComposeColor(Color.Black),
        horizon = WeatherTint.fromHex(bg.horizonHex).toComposeColor(Color.Black),
        panelSurface = panelBase.copy(alpha = p.opacity.toFloat())
    )
}

@Composable
@ReadOnlyComposable
internal fun isLargeWeatherFontScale(): Boolean = LocalDensity.current.fontScale >= WEATHER_LARGE_FONT_SCALE

@Composable
internal fun WeatherCard(
    title: String,
    @DrawableRes iconRes: Int,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier,
    bleeds: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(WeatherCardCornerRadius)
    Column(
        verticalArrangement = Arrangement.spacedBy(WeatherCardHeadingSpacing),
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.panelSurface, shape)
            .padding(top = WeatherCardPadding, bottom = WeatherCardHeadingSpacing)
    ) {
        WeatherCardHeading(
            title = title,
            iconRes = iconRes,
            palette = palette,
            modifier = Modifier.padding(horizontal = WeatherCardPadding)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (bleeds) 0.dp else WeatherCardPadding),
            content = content
        )
    }
}

@Composable
internal fun WeatherCardHeading(
    title: String,
    @DrawableRes iconRes: Int,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val locale = LocalLocale.current.platformLocale
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeatherHeadingGap),
        modifier = modifier.semantics(mergeDescendants = true) { heading() }
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = palette.quietText,
            modifier = Modifier.size(WeatherHeadingIconSize)
        )
        Text(
            text = title.uppercaseForLabel(locale),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = palette.quietText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun WeatherRule(palette: WeatherSkyPalette, modifier: Modifier = Modifier) {
    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(WeatherRuleHeight)
            .background(palette.ruleColor)
    )
}

@Immutable
internal data class WeatherRowItem(val tag: String, val label: String, val value: String)

@Composable
internal fun WeatherRows(rows: List<WeatherRowItem>, palette: WeatherSkyPalette, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        rows.forEachIndexed { index, item ->
            if (index > 0) WeatherRule(palette = palette)
            WeatherCardRow(
                label = item.label,
                value = item.value,
                palette = palette,
                modifier = Modifier.testTag(item.tag)
            )
        }
    }
}

@Composable
internal fun WeatherCardRow(label: String, value: String, palette: WeatherSkyPalette, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = WeatherRowVerticalPadding)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = value
            }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.primaryText,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.quietText,
            textAlign = TextAlign.End
        )
    }
}

@Composable
internal fun WeatherBeside(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    if (isLargeWeatherFontScale()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = modifier.fillMaxWidth()
        ) {
            Box(modifier = Modifier.fillMaxWidth()) { leading() }
            trailing()
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(WeatherCardPadding),
            modifier = modifier.fillMaxWidth()
        ) {
            Box(modifier = Modifier.weight(1f)) { leading() }
            trailing()
        }
    }
}

@Composable
internal fun WeatherGlyph(
    icon: WeatherIcon?,
    precipitationChance: Double?,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val chanceText = WeatherReadingFormatter.formatPrecipitationChance(precipitationChance) ?: " "
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
    ) {
        if (icon != null) {
            Icon(
                painter = painterResource(WeatherPresentationMapper.iconRes(icon)),
                contentDescription = null,
                tint = palette.primaryText,
                modifier = Modifier.size(WeatherGlyphIconSize)
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(WeatherGlyphIconSize)
            ) {
                Text(
                    text = "\u2014",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.quietText,
                    maxLines = 1
                )
            }
        }
        Text(
            text = chanceText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = palette.rainChanceTint,
            maxLines = 1
        )
    }
}
