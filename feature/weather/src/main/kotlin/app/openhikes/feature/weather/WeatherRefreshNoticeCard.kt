package app.openhikes.feature.weather

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val NoticeTextSpacing = 2.dp
private val NoticeIconSpacing = 10.dp
private val NoticeIconSize = 20.dp
private val ButtonIconSize = 18.dp
private val ButtonIconGap = 8.dp
private val ButtonProgressStroke = 2.dp

/**
 * Compact banner shown alongside a cached reading when a refresh failed or the forecast is stale,
 * keeping the cached weather and its age visible while offering an accessible refresh action.
 */
@Composable
internal fun WeatherRefreshNoticeCard(
    snapshot: WeatherSnapshot,
    nowEpochMillis: Long,
    refreshStatus: WeatherRefreshStatus,
    palette: WeatherSkyPalette,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val locale = LocalLocale.current.platformLocale
    val ageText = WeatherReadingFormatter.formatAge(snapshot.ageSeconds(nowEpochMillis), locale)
    val isRefreshing = refreshStatus == WeatherRefreshStatus.REFRESHING
    val isFailed = refreshStatus == WeatherRefreshStatus.FAILED
    val headline = when {
        isRefreshing -> stringResource(R.string.weather_refreshing_title)
        isFailed -> stringResource(R.string.weather_refresh_failed_title)
        else -> stringResource(R.string.weather_stale_title)
    }
    val subtitle = stringResource(R.string.weather_last_updated_ago, ageText)
    val buttonLabel = when {
        isRefreshing -> stringResource(R.string.weather_refreshing_button)
        isFailed -> stringResource(R.string.weather_retry_button)
        else -> stringResource(R.string.weather_refresh_button)
    }
    val shape = RoundedCornerShape(WeatherCardCornerRadius)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.panelSurface, shape)
            .padding(WeatherCardPadding)
    ) {
        WeatherBeside(
            leading = {
                WeatherRefreshNoticeStatus(
                    iconRes = if (isFailed) OpenHikesIcons.CloudOff else OpenHikesIcons.Schedule,
                    headline = headline,
                    subtitle = subtitle,
                    palette = palette
                )
            },
            trailing = {
                WeatherRefreshActionButton(
                    label = buttonLabel,
                    isRefreshing = isRefreshing,
                    palette = palette,
                    onClick = onRetry
                )
            }
        )
    }
}

@Composable
private fun WeatherRefreshNoticeStatus(
    @DrawableRes iconRes: Int,
    headline: String,
    subtitle: String,
    palette: WeatherSkyPalette
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoticeIconSpacing),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = palette.primaryText,
            modifier = Modifier.size(NoticeIconSize)
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(NoticeTextSpacing),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = headline,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.primaryText
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.quietText
            )
        }
    }
}

@Composable
private fun WeatherRefreshActionButton(
    label: String,
    isRefreshing: Boolean,
    palette: WeatherSkyPalette,
    onClick: () -> Unit
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = !isRefreshing,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = palette.panelSurface,
            contentColor = palette.primaryText,
            disabledContainerColor = palette.panelSurface,
            disabledContentColor = palette.primaryText
        ),
        modifier = Modifier
            .defaultMinSize(minWidth = WeatherTouchTarget, minHeight = WeatherTouchTarget)
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
    ) {
        if (isRefreshing) {
            CircularProgressIndicator(
                strokeWidth = ButtonProgressStroke,
                color = palette.primaryText,
                modifier = Modifier.size(ButtonIconSize)
            )
        } else {
            Icon(
                painter = painterResource(OpenHikesIcons.Refresh),
                contentDescription = null,
                modifier = Modifier.size(ButtonIconSize)
            )
        }
        Spacer(modifier = Modifier.width(ButtonIconGap))
        Text(text = label)
    }
}
