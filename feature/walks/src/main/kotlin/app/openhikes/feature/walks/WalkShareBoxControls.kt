package app.openhikes.feature.walks

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.ui.haptics.withChoiceHaptics
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ControlsPillSurfaceColor = Color(0xE0181C19)
private val ControlsGroupTrackColor = Color(0xFF2B312C)
private val ControlsSelectedChipColor = Color(0xFFE6EEE7)
private val ControlsSelectedTextColor = Color(0xFF141B16)
private val ControlsTouchTargetMin = 48.dp
private val ControlsCornerRadius = 28.dp
private val ControlsTrackCornerRadius = 27.dp
private val ControlsIconSize = 18.dp

/**
 * Material 3 Expressive dark tonal pill exposing style, figure selection, or line color options
 * for the selected share-card box, and a way to take it off the card. The card's stage stands it
 * beside that box.
 */
@Composable
internal fun WalkShareBoxControls(
    widget: WalkShareWidget,
    layout: WalkShareLayout,
    onAction: (WalkShareAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = ControlsPillSurfaceColor,
        contentColor = Color.White,
        shape = RoundedCornerShape(ControlsCornerRadius),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = modifier.testTag(OpenHikesTestTags.WALK_SHARE_CONTROLS)
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            StyleSegmentedToggle(
                widget = widget,
                currentStyle = layout.style(widget),
                onSelectStyle = withChoiceHaptics(layout.style(widget)) { style ->
                    onAction(WalkShareAction.SetBoxStyle(widget, style))
                }
            )
            when (widget) {
                WalkShareWidget.STATS -> FiguresMenuButton(
                    shownStats = layout.shownStats,
                    showsDate = layout.showsDate,
                    onToggleStat = { stat -> onAction(WalkShareAction.ToggleStat(stat)) },
                    onSetShowsDate = { shows -> onAction(WalkShareAction.SetShowsDate(shows)) }
                )
                WalkShareWidget.ROUTE, WalkShareWidget.ELEVATION -> LineColorSegmentedToggle(
                    currentColor = layout.lineColor,
                    onSelectColor = withChoiceHaptics(layout.lineColor) { color ->
                        onAction(WalkShareAction.SetLineColor(color))
                    }
                )
            }
            HideBoxButton(onHide = { onAction(WalkShareAction.SetBoxHidden(widget, hidden = true)) })
        }
    }
}

@Composable
private fun StyleSegmentedToggle(
    widget: WalkShareWidget,
    currentStyle: WalkShareBoxStyle,
    onSelectStyle: (WalkShareBoxStyle) -> Unit
) {
    val bareLabel = if (widget == WalkShareWidget.STATS) {
        stringResource(R.string.walk_share_style_text)
    } else {
        stringResource(R.string.walk_share_style_line)
    }
    SegmentedPillTrack(modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_STYLE)) {
        SegmentedPillOption(
            label = stringResource(R.string.walk_share_style_card),
            isSelected = currentStyle == WalkShareBoxStyle.CARD,
            onClick = { onSelectStyle(WalkShareBoxStyle.CARD) },
            modifier = Modifier.testTag(OpenHikesTestTags.walkShareStyleOption(WalkShareBoxStyle.CARD.rawValue))
        )
        SegmentedPillOption(
            label = bareLabel,
            isSelected = currentStyle == WalkShareBoxStyle.BARE,
            onClick = { onSelectStyle(WalkShareBoxStyle.BARE) },
            modifier = Modifier.testTag(OpenHikesTestTags.walkShareStyleOption(WalkShareBoxStyle.BARE.rawValue))
        )
    }
}

@Composable
private fun LineColorSegmentedToggle(currentColor: WalkShareLineColor, onSelectColor: (WalkShareLineColor) -> Unit) {
    SegmentedPillTrack(modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_LINE_COLOR)) {
        for (option in WalkShareLineColor.pickerOrder) {
            SegmentedPillOption(
                label = stringResource(lineColorLabel(option)),
                isSelected = currentColor == option,
                onClick = { onSelectColor(option) },
                modifier = Modifier.testTag(OpenHikesTestTags.walkShareLineColorOption(option.rawValue))
            )
        }
    }
}

private fun lineColorLabel(color: WalkShareLineColor): Int = when (color) {
    WalkShareLineColor.WHITE -> R.string.walk_share_line_color_white
    WalkShareLineColor.TRAIL -> R.string.walk_share_line_color_trail
    WalkShareLineColor.BLACK -> R.string.walk_share_line_color_black
}

@Composable
private fun SegmentedPillTrack(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        color = ControlsGroupTrackColor,
        shape = RoundedCornerShape(ControlsTrackCornerRadius),
        modifier = modifier
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(3.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun SegmentedPillOption(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = if (isSelected) ControlsSelectedChipColor else Color.Transparent,
        contentColor = if (isSelected) ControlsSelectedTextColor else Color.White,
        shape = CircleShape,
        modifier = modifier
            .defaultMinSize(minWidth = ControlsTouchTargetMin, minHeight = ControlsTouchTargetMin)
            .semantics {
                role = Role.RadioButton
                selected = isSelected
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Takes the box off the card. The Layout menu puts it back. */
@Composable
private fun HideBoxButton(onHide: () -> Unit) {
    IconButton(
        onClick = onHide,
        colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White),
        modifier = Modifier
            .defaultMinSize(minWidth = ControlsTouchTargetMin, minHeight = ControlsTouchTargetMin)
            .testTag(OpenHikesTestTags.WALK_SHARE_HIDE)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.VisibilityOff),
            contentDescription = stringResource(R.string.walk_share_hide)
        )
    }
}

@Composable
private fun FiguresMenuButton(
    shownStats: List<WalkShareStat>,
    showsDate: Boolean,
    onToggleStat: (WalkShareStat) -> Unit,
    onSetShowsDate: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        FilledTonalButton(
            onClick = { expanded = true },
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = ControlsGroupTrackColor,
                contentColor = Color.White
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_FIGURES)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.FormatListBulleted),
                contentDescription = null,
                modifier = Modifier.size(ControlsIconSize)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.walk_share_figures_label),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1
            )
        }

        FiguresDropdownMenu(
            expanded = expanded,
            shownStats = shownStats,
            showsDate = showsDate,
            onDismiss = { expanded = false },
            onToggleStat = onToggleStat,
            onSetShowsDate = onSetShowsDate
        )
    }
}

/**
 * Which figures the box prints. At the limit the ones not shown are disabled, and the last one shown
 * cannot be switched off, which is the rule [app.openhikes.core.model.WalkShareLayout.toggling]
 * keeps whatever the menu does. The date is apart from them: it is printed under the trail's name,
 * and costs none of the figures' places.
 */
@Composable
private fun FiguresDropdownMenu(
    expanded: Boolean,
    shownStats: List<WalkShareStat>,
    showsDate: Boolean,
    onDismiss: () -> Unit,
    onToggleStat: (WalkShareStat) -> Unit,
    onSetShowsDate: (Boolean) -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        for (stat in WalkShareStat.menuOrder) {
            val isOn = stat in shownStats
            val isEnabled = if (isOn) shownStats.size > 1 else shownStats.size < WalkShareStat.MAXIMUM_SHOWN
            WalkShareCheckMenuItem(
                label = stringResource(WalkShareFormatting.fullNameRes(stat)),
                icon = WalkShareFormatting.iconRes(stat),
                isOn = isOn,
                enabled = isEnabled,
                onClick = { onToggleStat(stat) },
                modifier = Modifier.testTag(OpenHikesTestTags.walkShareFigureOption(stat.rawValue))
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = {
                Text(text = stringResource(R.string.walk_share_stat_date), style = MaterialTheme.typography.bodyLarge)
            },
            leadingIcon = { Icon(painter = painterResource(OpenHikesIcons.CalendarToday), contentDescription = null) },
            trailingIcon = { Switch(checked = showsDate, onCheckedChange = null) },
            onClick = { onSetShowsDate(!showsDate) },
            modifier = Modifier
                .semantics {
                    role = Role.Switch
                    toggleableState = ToggleableState(showsDate)
                }
                .testTag(OpenHikesTestTags.WALK_SHARE_SHOW_DATE)
        )
    }
}

/**
 * A menu item that is on or off, marked with a check when on, and read by TalkBack as a checkbox in
 * that state.
 */
@Composable
internal fun WalkShareCheckMenuItem(
    label: String,
    @DrawableRes icon: Int,
    isOn: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    DropdownMenuItem(
        text = { Text(text = label, style = MaterialTheme.typography.bodyLarge) },
        leadingIcon = { Icon(painter = painterResource(icon), contentDescription = null) },
        trailingIcon = if (isOn) {
            { Icon(painter = painterResource(OpenHikesIcons.Check), contentDescription = null) }
        } else {
            null
        },
        enabled = enabled,
        onClick = onClick,
        modifier = modifier.semantics {
            role = Role.Checkbox
            toggleableState = ToggleableState(isOn)
        }
    )
}
