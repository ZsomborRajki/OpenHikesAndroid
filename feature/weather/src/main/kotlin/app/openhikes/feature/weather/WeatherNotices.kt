package app.openhikes.feature.weather

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherCredit
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val UnavailableGlyphSize = 48.dp
private val UnavailableVerticalPadding = 24.dp
private val UnavailableSpacing = 8.dp
private val AlertIconSize = 24.dp
private val AlertOpenIconSize = 18.dp
private val AlertTextSpacing = 2.dp
private val AlertVerticalPadding = 4.dp
private val FooterLinkSpacing = 16.dp

private val AlertSeverityLabels: Map<WeatherAlertSeverity, Int> = mapOf(
    WeatherAlertSeverity.EXTREME to R.string.weather_warning_severity_extreme,
    WeatherAlertSeverity.SEVERE to R.string.weather_warning_severity_severe,
    WeatherAlertSeverity.MODERATE to R.string.weather_warning_severity_moderate,
    WeatherAlertSeverity.MINOR to R.string.weather_warning_severity_minor
)

@Composable
internal fun WeatherUnavailableNotice(
    placeName: String?,
    retriesAutomatically: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val heading = if (placeName != null) {
        stringResource(R.string.weather_unavailable_title_place, placeName)
    } else {
        stringResource(R.string.weather_unavailable_title_here)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(UnavailableSpacing),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = UnavailableVerticalPadding)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.CloudOff),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(UnavailableGlyphSize)
        )
        Text(
            text = heading,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(OpenHikesTestTags.WEATHER_DETAIL_UNAVAILABLE)
        )
        Text(
            text = if (retriesAutomatically) {
                stringResource(R.string.weather_unavailable_body)
            } else {
                stringResource(R.string.weather_place_unavailable_body)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        FilledTonalButton(
            onClick = onRetry,
            modifier = Modifier.testTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
        ) {
            Text(text = stringResource(R.string.weather_retry_button))
        }
    }
}

/** The official warnings in force, each opening its own page at the authority that issued it. */
@Composable
internal fun WeatherAlertsCard(
    alerts: List<WeatherAlertSummary>,
    staleCheckAgeSeconds: Long?,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    WeatherCard(containerColor = MaterialTheme.colorScheme.errorContainer, modifier = modifier) {
        if (staleCheckAgeSeconds != null) {
            val age = WeatherReadingFormatter.formatAge(staleCheckAgeSeconds, LocalLocale.current.platformLocale)
            Text(
                text = stringResource(R.string.weather_warnings_last_checked_ago, age),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current,
                modifier = Modifier.testTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE)
            )
        }
        alerts.forEach { alert ->
            val openHint = stringResource(R.string.weather_warning_open_hint, alert.source)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = WeatherTouchTarget)
                    .clickable(role = Role.Button, onClickLabel = openHint) {
                        onOpenUrl(alert.detailsUrl)
                    }
                    .semantics(mergeDescendants = true) {
                        onClick(label = openHint, action = null)
                    }
                    .padding(vertical = AlertVerticalPadding)
                    .testTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)
            ) {
                Icon(
                    painter = painterResource(
                        if (alert.severity.rank >= WeatherAlertSeverity.SEVERE.rank) {
                            OpenHikesIcons.Warning
                        } else {
                            OpenHikesIcons.Info
                        }
                    ),
                    contentDescription = null,
                    modifier = Modifier.size(AlertIconSize)
                )
                WeatherAlertText(alert = alert, modifier = Modifier.weight(1f))
                Icon(
                    painter = painterResource(OpenHikesIcons.OpenInNew),
                    contentDescription = null,
                    modifier = Modifier.size(AlertOpenIconSize)
                )
            }
        }
    }
}

@Composable
private fun WeatherAlertText(alert: WeatherAlertSummary, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    Column(verticalArrangement = Arrangement.spacedBy(AlertTextSpacing), modifier = modifier) {
        // Authorities word their warnings in their own language (NWS: English) whatever the app's
        // language, so TalkBack is told to read the title with that language's voice.
        val title = remember(alert.summary, alert.languageTag) {
            val language = alert.languageTag
            if (language == null) {
                AnnotatedString(alert.summary)
            } else {
                AnnotatedString(alert.summary, SpanStyle(localeList = LocaleList(language)))
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = color
        )
        // The authority's grade in words, so it is read out and not carried by the icon alone.
        AlertSeverityLabels[alert.severity]?.let { labelRes ->
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = color
            )
        }
        Text(
            text = stringResource(R.string.weather_warning_issued_by, alert.source),
            style = MaterialTheme.typography.bodyMedium,
            color = color
        )
    }
}

/** The provider's credit and license, as links at the end of every state of the sheet. */
@Composable
internal fun WeatherDataLinks(onOpenUrl: (String) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(FooterLinkSpacing),
        modifier = modifier.fillMaxWidth()
    ) {
        WeatherDataLink(
            text = stringResource(R.string.weather_attribution_full),
            testTag = OpenHikesTestTags.WEATHER_ATTRIBUTION,
            onClick = { onOpenUrl(WeatherCredit.WEBSITE_URL) }
        )
        WeatherDataLink(
            text = stringResource(R.string.weather_legal_link),
            testTag = OpenHikesTestTags.WEATHER_LEGAL_LINK,
            onClick = { onOpenUrl(WeatherCredit.LICENSE_URL) }
        )
    }
}

@Composable
private fun WeatherDataLink(text: String, testTag: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .defaultMinSize(minWidth = WeatherTouchTarget, minHeight = WeatherTouchTarget)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.weather_open_external_link),
                onClick = onClick
            )
            .testTag(testTag)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
    }
}
