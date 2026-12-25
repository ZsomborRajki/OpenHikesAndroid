package app.openhikes.feature.routeedit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapSheetSurface
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val CheckCardCorner = 24.dp
private val ChoiceCorner = 16.dp
private val TouchTargetMin = 48.dp
private val ChoiceIconSize = 20.dp
private val ChoiceBorderWidth = 1.5.dp
private const val OPTION_LETTER_BASE = 'A'.code

private data class ChoiceCopy(
    val title: String,
    val visibleSubtitle: String,
    val spokenDescription: String,
    val testTag: String
)

/**
 * Sections-to-Check review card listing each snapped, ambiguous, or gap stretch from trail matching
 * with map focus and reversible Trail / GPS / Alternative selection.
 */
@Composable
internal fun RouteChecksCard(
    checks: List<RouteCheckDisplayItem>,
    distanceUnit: DistanceUnit,
    enabled: Boolean,
    lockedBySteps: Boolean,
    onFocusCheck: (Int) -> Unit,
    onChooseCheck: (Int, RouteCheck.Choice) -> Unit,
    modifier: Modifier = Modifier
) {
    if (checks.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.route_edit_checks_section),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(CheckCardCorner),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(OpenHikesTestTags.ROUTE_CHECKS_CARD)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                checks.forEachIndexed { index, item ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    RouteCheckSectionItem(
                        item = item,
                        sectionNumber = index + 1,
                        distanceUnit = distanceUnit,
                        enabled = enabled && !lockedBySteps,
                        onFocus = { onFocusCheck(item.check.id) },
                        onChoose = { choice -> onChooseCheck(item.check.id, choice) }
                    )
                }
                if (lockedBySteps) {
                    Text(
                        text = stringResource(R.string.route_edit_checks_locked_footnote),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * One-tap acknowledgement button marking unchecked trail-match stretches and carried ends as looked
 * at without modifying the saved route geometry.
 */
@Composable
internal fun RouteLooksGoodButton(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.ROUTE_CHECKS_CONFIRM)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.CheckCircle),
            contentDescription = null,
            modifier = Modifier.size(ChoiceIconSize)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = stringResource(R.string.route_edit_checks_looks_good))
    }
}

@Composable
private fun RouteCheckSectionItem(
    item: RouteCheckDisplayItem,
    sectionNumber: Int,
    distanceUnit: DistanceUnit,
    enabled: Boolean,
    onFocus: () -> Unit,
    onChoose: (RouteCheck.Choice) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.routeCheckItem(item.check.id)),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = routeCheckPrompt(item.check),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onFocus,
                modifier = Modifier
                    .defaultMinSize(minWidth = TouchTargetMin, minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.ROUTE_CHECK_SHOW)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Map),
                    contentDescription = stringResource(R.string.route_edit_checks_show_on_map, sectionNumber),
                    tint = if (item.isFocused) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item.availableChoices.forEach { choice ->
                val copy = choiceCopy(
                    check = item.check,
                    choice = choice,
                    meters = item.choiceMeters[choice] ?: 0.0,
                    distanceUnit = distanceUnit
                )
                RouteCheckChoiceRow(
                    copy = copy,
                    isSelected = item.check.choice == choice,
                    enabled = enabled,
                    onClick = { onChoose(choice) }
                )
            }
        }
    }
}

@Composable
private fun RouteCheckChoiceRow(copy: ChoiceCopy, isSelected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val containerColor = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.mapSheetSurface
    }
    val contentColor = if (isSelected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val iconTint = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val border = if (isSelected) BorderStroke(ChoiceBorderWidth, MaterialTheme.colorScheme.primary) else null
    val iconRes = if (isSelected) OpenHikesIcons.CheckCircle else OpenHikesIcons.RadioButtonUnchecked
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(ChoiceCorner),
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = TouchTargetMin)
            .testTag(copy.testTag)
            .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.RadioButton
                selected = isSelected
                contentDescription = copy.spokenDescription
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(ChoiceIconSize)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = copy.title, style = MaterialTheme.typography.titleSmall, color = contentColor)
                Text(
                    text = copy.visibleSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun routeCheckPrompt(check: RouteCheck): String {
    val base = when (check.kind) {
        RouteCheck.Kind.SNAPPED -> stringResource(R.string.route_edit_check_prompt_snapped)
        RouteCheck.Kind.AMBIGUOUS -> stringResource(R.string.route_edit_check_prompt_ambiguous)
        RouteCheck.Kind.GAP -> if (check.isBridged) {
            stringResource(R.string.route_edit_check_prompt_gap_bridged)
        } else {
            stringResource(R.string.route_edit_check_prompt_gap_straight)
        }
    }
    val unobserved = check.unobservedSeconds?.takeIf { check.kind == RouteCheck.Kind.GAP && it > 0.0 }
    return if (unobserved != null) {
        stringResource(
            R.string.route_edit_check_gap_lead,
            HikeMetricsFormatter.formatDuration(unobserved),
            base
        )
    } else {
        base
    }
}

@Composable
private fun choiceCopy(
    check: RouteCheck,
    choice: RouteCheck.Choice,
    meters: Double,
    distanceUnit: DistanceUnit
): ChoiceCopy {
    val formattedDistance = HikeMetricsFormatter.formatDistance(meters, distanceUnit)
    return when (choice) {
        RouteCheck.Choice.Matched -> {
            val title = check.trailName?.takeIf(String::isNotBlank)?.let {
                stringResource(R.string.route_edit_check_choice_use_named, it)
            } ?: stringResource(R.string.route_edit_check_choice_use_trail)
            val subtitle = stringResource(R.string.route_edit_check_subtitle_snapped, formattedDistance)
            val spokenSub = stringResource(R.string.route_edit_check_spoken_snapped, formattedDistance)
            ChoiceCopy(
                title = title,
                visibleSubtitle = subtitle,
                spokenDescription = "$title. $spokenSub",
                testTag = OpenHikesTestTags.REVIEW_CHOICE_TRAIL
            )
        }
        RouteCheck.Choice.Gps -> {
            val isGap = check.kind == RouteCheck.Kind.GAP
            val title = stringResource(
                if (isGap) R.string.route_edit_check_choice_draw_straight else R.string.route_edit_check_choice_use_gps
            )
            val subtitle = stringResource(
                if (isGap) R.string.route_edit_check_subtitle_straight else R.string.route_edit_check_subtitle_gps,
                formattedDistance
            )
            val spokenSub = stringResource(
                if (isGap) R.string.route_edit_check_spoken_straight else R.string.route_edit_check_spoken_gps,
                formattedDistance
            )
            ChoiceCopy(
                title = title,
                visibleSubtitle = subtitle,
                spokenDescription = "$title. $spokenSub",
                testTag = OpenHikesTestTags.REVIEW_CHOICE_GPS
            )
        }
        is RouteCheck.Choice.Alternative -> alternativeChoiceCopy(
            check = check,
            alternativeId = choice.id,
            formattedDistance = formattedDistance
        )
    }
}

@Composable
private fun alternativeChoiceCopy(check: RouteCheck, alternativeId: Int, formattedDistance: String): ChoiceCopy {
    val index = check.alternatives.indexOfFirst { it.id == alternativeId }.coerceAtLeast(0)
    val letter = (OPTION_LETTER_BASE + index).toChar().toString()
    val trailName = check.alternatives.getOrNull(index)
        ?.trailNames
        ?.filter(String::isNotBlank)
        ?.takeIf { it.isNotEmpty() }
        ?.joinToString(", ")
        ?: stringResource(R.string.route_edit_check_unnamed_trail)
    val title = stringResource(R.string.route_edit_check_choice_option, letter)
    val subtitle = stringResource(R.string.route_edit_check_subtitle_alternative, trailName, formattedDistance)
    val spokenSub = stringResource(R.string.route_edit_check_spoken_alternative, trailName, formattedDistance)
    return ChoiceCopy(
        title = title,
        visibleSubtitle = subtitle,
        spokenDescription = "$title. $spokenSub",
        testTag = OpenHikesTestTags.reviewChoiceAlternative(alternativeId)
    )
}
