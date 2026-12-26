package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val NoticeItemSpacing = 8.dp
private val NoticeSpacing = 4.dp
private val NoticeCornerRadius = 12.dp
private val NoticeIconSize = 18.dp
private val NoticeHorizontalPadding = 12.dp
private val NoticeVerticalPadding = 6.dp
private val RetryTouchSize = 48.dp
private const val ACCESSIBILITY_FONT_SCALE_THRESHOLD = 1.5f

/** Tell the hiker when silence means missing trail data or a voice problem. */
@Composable
fun JunctionWarningsNotice(
    speechStatus: JunctionSpeechStatus,
    coverage: TrailJunctionCoverage,
    onRetrySpeech: () -> Unit,
    modifier: Modifier = Modifier
) {
    when {
        speechStatus.isUnavailable -> JunctionSpeechUnavailableNotice(
            status = speechStatus,
            onRetry = onRetrySpeech,
            modifier = modifier
        )
        coverage == TrailJunctionCoverage.NONE -> JunctionCoverageNotice(
            messageRes = R.string.sheet_action_junction_warnings_no_trail_data,
            modifier = modifier
        )
        coverage == TrailJunctionCoverage.PARTIAL -> JunctionCoverageNotice(
            messageRes = R.string.sheet_action_junction_warnings_partial_trail_data,
            modifier = modifier
        )
    }
}

@Composable
private fun JunctionCoverageNotice(messageRes: Int, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NoticeItemSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NoticeHorizontalPadding, vertical = NoticeVerticalPadding)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Info),
                contentDescription = null,
                modifier = Modifier.size(NoticeIconSize)
            )
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .testTag(OpenHikesTestTags.MAP_JUNCTION_COVERAGE_NOTICE)
            )
        }
    }
}

@Composable
private fun JunctionSpeechUnavailableNotice(
    status: JunctionSpeechStatus,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val messageRes = if (status == JunctionSpeechStatus.UNSUPPORTED_LANGUAGE) {
        R.string.sheet_action_junction_warnings_unavailable_language
    } else {
        R.string.sheet_action_junction_warnings_unavailable_failed
    }
    val showRetry = status == JunctionSpeechStatus.FAILED
    val isLargeFont = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE_THRESHOLD

    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        if (isLargeFont && showRetry) {
            Column(
                modifier = Modifier.padding(horizontal = NoticeHorizontalPadding, vertical = NoticeVerticalPadding),
                verticalArrangement = Arrangement.spacedBy(NoticeSpacing)
            ) {
                JunctionSpeechNoticeContent(messageRes = messageRes, modifier = Modifier.fillMaxWidth())
                JunctionSpeechRetryButton(onRetry = onRetry, modifier = Modifier.align(Alignment.End))
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NoticeItemSpacing),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NoticeHorizontalPadding, vertical = NoticeVerticalPadding)
            ) {
                JunctionSpeechNoticeContent(messageRes = messageRes, modifier = Modifier.weight(1f))
                if (showRetry) {
                    JunctionSpeechRetryButton(onRetry = onRetry)
                }
            }
        }
    }
}

@Composable
private fun JunctionSpeechNoticeContent(messageRes: Int, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoticeItemSpacing),
        modifier = modifier
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Warning),
            contentDescription = null,
            modifier = Modifier.size(NoticeIconSize)
        )
        Text(
            text = stringResource(messageRes),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .weight(1f)
                .testTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_UNAVAILABLE)
        )
    }
}

@Composable
private fun JunctionSpeechRetryButton(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        onClick = onRetry,
        modifier = modifier
            .defaultMinSize(minHeight = RetryTouchSize)
            .testTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_RETRY)
    ) {
        Text(
            text = stringResource(R.string.sheet_action_junction_warnings_retry),
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
