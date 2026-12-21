package app.openhikes.feature.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.ui.components.MapControlButton
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private val BadgeHorizontalPadding = 12.dp
private val BadgeVerticalPadding = 8.dp
private val BadgeContentSpacing = 8.dp
private val BadgeIconSize = 20.dp
private val BadgeProgressSize = 18.dp
private val BadgeProgressStroke = 2.dp
private val BadgeMinHeight = 40.dp
private const val STALE_CONTENT_ALPHA = 0.45f

/** The spoken age counts in minutes. */
private const val SPOKEN_AGE_INTERVAL_MILLIS = 60_000L

/**
 * Leaf slot observing [badgeStateFlow] so weather refreshes and staleness deadlines never trigger
 * recompositions in the root map shell.
 */
@Composable
fun WeatherBadgeSlot(
    badgeStateFlow: StateFlow<WeatherBadgeState>,
    temperatureUnit: TemperatureUnit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() }
) {
    val state by badgeStateFlow.collectAsStateWithLifecycle()
    WeatherBadge(
        state = state,
        temperatureUnit = temperatureUnit,
        onClick = onClick,
        modifier = modifier,
        nowEpochMillisProvider = nowEpochMillisProvider
    )
}

/**
 * Material 3 Expressive floating weather capsule positioned over the live map.
 *
 * Renders nothing for [WeatherBadgeState.Idle]; shows a compact progress ring, icon + rounded
 * temperature (dimmed once stale), or dimmed cloud-off glyph when unavailable.
 */
@Composable
fun WeatherBadge(
    state: WeatherBadgeState,
    temperatureUnit: TemperatureUnit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    policy: WeatherPollingPolicy = WeatherPollingPolicy.Standard,
    nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() }
) {
    if (state is WeatherBadgeState.Idle) return

    val isStale = rememberWeatherStaleness(
        state = state,
        policy = policy,
        nowEpochMillisProvider = nowEpochMillisProvider
    )
    val isDimmed = when (state) {
        WeatherBadgeState.Idle, is WeatherBadgeState.Loading -> false
        is WeatherBadgeState.Reading -> isStale
        is WeatherBadgeState.Unavailable -> true
    }
    val containerColor = MaterialTheme.colorScheme.mapControlSurface
    val contentColor = if (isDimmed) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = STALE_CONTENT_ALPHA).compositeOver(containerColor)
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val accessibilityLabel = badgeAccessibilityLabel(state.subject)
    val spokenAt = rememberSpokenAgeClock(state, isStale, nowEpochMillisProvider)
    val accessibilityValue = badgeSpokenValue(state, temperatureUnit, isStale, spokenAt)
    val clickHint = stringResource(R.string.weather_badge_click_label)

    MapControlButton(
        onClick = onClick,
        containerColor = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityLabel
                stateDescription = accessibilityValue
                onClick(label = clickHint, action = null)
            }
            .testTag(OpenHikesTestTags.WEATHER_BADGE)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BadgeContentSpacing),
            modifier = Modifier
                .heightIn(min = BadgeMinHeight)
                .padding(horizontal = BadgeHorizontalPadding, vertical = BadgeVerticalPadding)
        ) {
            WeatherBadgeContent(state = state, temperatureUnit = temperatureUnit)
        }
    }
}

@Composable
private fun rememberWeatherStaleness(
    state: WeatherBadgeState,
    policy: WeatherPollingPolicy,
    nowEpochMillisProvider: () -> Long
): Boolean {
    val capturedAt = state.snapshot?.capturedAtEpochMillis
    var isStale by remember(capturedAt, policy) {
        mutableStateOf(
            state.snapshot?.isStale(nowEpochMillisProvider(), policy) == true
        )
    }
    LaunchedEffect(capturedAt, policy) {
        val snapshot = state.snapshot
        if (snapshot == null) {
            isStale = false
            return@LaunchedEffect
        }
        val now = nowEpochMillisProvider()
        if (snapshot.isStale(now, policy)) {
            isStale = true
        } else {
            isStale = false
            val remainingMillis = (snapshot.stalenessEpochMillis(policy) - now).coerceAtLeast(0L)
            delay(remainingMillis)
            isStale = true
        }
    }
    return isStale
}

/**
 * The time a stale reading's age is spoken from. Nothing else runs the badge while the forecast
 * stays the same, so without this TalkBack would keep saying how old the reading once was.
 */
@Composable
private fun rememberSpokenAgeClock(
    state: WeatherBadgeState,
    isStale: Boolean,
    nowEpochMillisProvider: () -> Long
): Long {
    val capturedAt = state.snapshot?.capturedAtEpochMillis
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentNow by rememberUpdatedState(nowEpochMillisProvider)
    var now by remember(capturedAt, isStale) { mutableLongStateOf(nowEpochMillisProvider()) }
    LaunchedEffect(capturedAt, isStale, lifecycleOwner) {
        if (!isStale) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = currentNow()
                delay(SPOKEN_AGE_INTERVAL_MILLIS)
            }
        }
    }
    return now
}

@Composable
private fun WeatherBadgeContent(state: WeatherBadgeState, temperatureUnit: TemperatureUnit) {
    val contentColor = LocalContentColor.current
    when (state) {
        WeatherBadgeState.Idle -> Unit
        is WeatherBadgeState.Loading -> {
            CircularProgressIndicator(
                strokeWidth = BadgeProgressStroke,
                color = contentColor,
                modifier = Modifier.size(BadgeProgressSize)
            )
        }
        is WeatherBadgeState.Reading -> {
            state.snapshot.icon?.let { icon ->
                Icon(
                    painter = painterResource(WeatherPresentationMapper.iconRes(icon)),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(BadgeIconSize)
                )
            }
            Text(
                text = WeatherReadingFormatter.formatTemperatureNarrow(
                    celsius = state.snapshot.temperatureCelsius,
                    unit = temperatureUnit
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1
            )
        }
        is WeatherBadgeState.Unavailable -> {
            Icon(
                painter = painterResource(OpenHikesIcons.CloudOff),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(BadgeIconSize)
            )
        }
    }
}

@Composable
@ReadOnlyComposable
private fun badgeAccessibilityLabel(subject: WeatherSubject?): String = when (subject) {
    null, is WeatherSubject.Me -> stringResource(R.string.weather_badge_label_here)
    is WeatherSubject.Place -> stringResource(R.string.weather_badge_label_place, subject.name)
    is WeatherSubject.Trail -> stringResource(R.string.weather_badge_label_trail)
}

@Composable
@ReadOnlyComposable
private fun badgeSpokenValue(
    state: WeatherBadgeState,
    temperatureUnit: TemperatureUnit,
    isStale: Boolean,
    nowEpochMillis: Long
): String = when (state) {
    WeatherBadgeState.Idle -> ""
    is WeatherBadgeState.Loading -> stringResource(R.string.weather_badge_loading)
    is WeatherBadgeState.Unavailable -> stringResource(R.string.weather_badge_unavailable)
    is WeatherBadgeState.Reading -> {
        val temp = WeatherReadingFormatter.formatTemperatureSpoken(
            celsius = state.snapshot.temperatureCelsius,
            unit = temperatureUnit
        )
        val condition = stringResource(WeatherPresentationMapper.conditionStringRes(state.snapshot.conditionCode))
        if (isStale) {
            val age = WeatherReadingFormatter.formatAge(state.snapshot.ageSeconds(nowEpochMillis))
            stringResource(R.string.weather_badge_stale_value, temp, condition, age)
        } else {
            stringResource(R.string.weather_badge_fresh_value, temp, condition)
        }
    }
}
