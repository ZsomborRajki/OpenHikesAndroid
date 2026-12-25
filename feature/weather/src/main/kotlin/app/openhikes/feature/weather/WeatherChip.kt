package app.openhikes.feature.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPollingPolicy
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private val ChipHorizontalPadding = 10.dp
private val ChipVerticalPadding = 6.dp
private val ChipContentSpacing = 6.dp
private val ChipCornerRadius = 12.dp
private val ChipIconSize = 20.dp
private val ChipProgressSize = 18.dp
private val ChipProgressStroke = 2.dp
private val ChipMinHeight = 40.dp
private const val STALE_CONTENT_ALPHA = 0.45f

/**
 * Leaf slot observing [badgeStateFlow] so weather refreshes and staleness deadlines never trigger
 * recompositions in the sheet around the chip.
 *
 * [about] is the trail or place the sheet shows, or `null` on a sheet about the hiker. The one
 * reading the app keeps can be about somewhere else: a recording holds it on the hiker while they
 * look at another hike. The chip then shows no temperature, never the wrong one, and still opens
 * the forecast there.
 *
 * [onOpenForecast] is given the place whose own forecast to open, or `null` for the forecast of the
 * reading shown. A trail's reading follows the hiker along it, so its forecast is the reading's.
 */
@Composable
fun WeatherChipSlot(
    badgeStateFlow: StateFlow<WeatherBadgeState>,
    temperatureUnit: TemperatureUnit,
    onOpenForecast: (place: WeatherSubject?) -> Unit,
    modifier: Modifier = Modifier,
    about: WeatherSubject? = null,
    nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() }
) {
    val state by badgeStateFlow.collectAsStateWithLifecycle()
    if (about == null || state is WeatherBadgeState.Idle || state.subject?.key == about.key) {
        WeatherChip(
            state = state,
            temperatureUnit = temperatureUnit,
            onClick = { onOpenForecast(about as? WeatherSubject.Place) },
            modifier = modifier,
            nowEpochMillisProvider = nowEpochMillisProvider
        )
    } else {
        WeatherChipSurface(
            label = chipAccessibilityLabel(about),
            value = null,
            onClick = { onOpenForecast(about) },
            modifier = modifier
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.PartlyCloudyDay),
                contentDescription = null,
                modifier = Modifier.size(ChipIconSize)
            )
        }
    }
}

/**
 * The weather at a glance, beside a sheet's title where Google Maps has it: the sky's icon and the
 * temperature on a small tonal chip that opens the forecast.
 *
 * Renders nothing for [WeatherBadgeState.Idle]; shows a compact progress ring, icon + rounded
 * temperature (dimmed once stale), or dimmed cloud-off glyph when unavailable.
 */
@Composable
fun WeatherChip(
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
    WeatherChipSurface(
        label = chipAccessibilityLabel(state.subject),
        value = chipSpokenValue(state, temperatureUnit, isStale, nowEpochMillisProvider),
        onClick = onClick,
        modifier = modifier,
        isDimmed = isDimmed
    ) {
        WeatherChipContent(state = state, temperatureUnit = temperatureUnit)
    }
}

/** The chip's tonal shape, its one spoken [label] and [value], and its tap. */
@Composable
private fun WeatherChipSurface(
    label: String,
    value: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDimmed: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val contentColor = if (isDimmed) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = STALE_CONTENT_ALPHA).compositeOver(containerColor)
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val clickHint = stringResource(R.string.weather_chip_click_label)

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(ChipCornerRadius),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .semantics(mergeDescendants = true) {
                contentDescription = label
                if (value != null) stateDescription = value
                onClick(label = clickHint, action = null)
            }
            .testTag(OpenHikesTestTags.WEATHER_CHIP)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ChipContentSpacing),
            modifier = Modifier
                .heightIn(min = ChipMinHeight)
                .padding(horizontal = ChipHorizontalPadding, vertical = ChipVerticalPadding),
            content = content
        )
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
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, capturedAt, policy) {
        val snapshot = state.snapshot ?: return@LaunchedEffect
        // A delay counts awake time. Check wall time again after the phone has slept.
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val now = nowEpochMillisProvider()
            isStale = snapshot.isStale(now, policy)
            if (!isStale) {
                delay((snapshot.stalenessEpochMillis(policy) - now).coerceAtLeast(0L))
                isStale = true
            }
        }
    }
    return isStale
}

@Composable
private fun WeatherChipContent(state: WeatherBadgeState, temperatureUnit: TemperatureUnit) {
    val contentColor = LocalContentColor.current
    when (state) {
        WeatherBadgeState.Idle -> Unit
        is WeatherBadgeState.Loading -> {
            CircularProgressIndicator(
                strokeWidth = ChipProgressStroke,
                color = contentColor,
                modifier = Modifier.size(ChipProgressSize)
            )
        }
        is WeatherBadgeState.Reading -> {
            state.snapshot.icon?.let { icon ->
                Icon(
                    painter = painterResource(WeatherPresentationMapper.iconRes(icon)),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(ChipIconSize)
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
                modifier = Modifier.size(ChipIconSize)
            )
        }
    }
}

@Composable
@ReadOnlyComposable
private fun chipAccessibilityLabel(subject: WeatherSubject?): String = when (subject) {
    null, is WeatherSubject.Me -> stringResource(R.string.weather_chip_label_here)
    is WeatherSubject.Place -> stringResource(R.string.weather_chip_label_place, subject.name)
    is WeatherSubject.Trail -> stringResource(R.string.weather_chip_label_trail)
}

@Composable
@ReadOnlyComposable
private fun chipSpokenValue(
    state: WeatherBadgeState,
    temperatureUnit: TemperatureUnit,
    isStale: Boolean,
    nowEpochMillisProvider: () -> Long
): String = when (state) {
    WeatherBadgeState.Idle -> ""
    is WeatherBadgeState.Loading -> stringResource(R.string.weather_chip_loading)
    is WeatherBadgeState.Unavailable -> stringResource(R.string.weather_chip_unavailable)
    is WeatherBadgeState.Reading -> {
        val temp = WeatherReadingFormatter.formatTemperatureSpoken(
            celsius = state.snapshot.temperatureCelsius,
            unit = temperatureUnit
        )
        val condition = stringResource(WeatherPresentationMapper.conditionStringRes(state.snapshot.conditionCode))
        if (isStale) {
            val age = WeatherReadingFormatter.formatAge(state.snapshot.ageSeconds(nowEpochMillisProvider()))
            stringResource(R.string.weather_chip_stale_value, temp, condition, age)
        } else {
            stringResource(R.string.weather_chip_fresh_value, temp, condition)
        }
    }
}
