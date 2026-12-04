package app.openhikes.feature.walks

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ControlsPillSurfaceColor = Color(0xE0181C19)
private val ControlsGroupTrackColor = Color(0xFF2B312C)
private val ControlsSelectedChipColor = Color(0xFFE6EEE7)
private val ControlsSelectedTextColor = Color(0xFF141B16)
private val ControlsTouchTargetMin = 48.dp
private val ControlsCornerRadius = 28.dp
private val ControlsTrackCornerRadius = 27.dp
private val ControlsMinBottomClearance = 44.dp
private val ControlsWordmarkGap = 8.dp
private val ControlsIconSize = 18.dp

/**
 * Floating Material 3 Expressive dark tonal pill docked above the bottom wordmark band, exposing
 * style, figure selection, or line color options for whichever share-card box is currently selected.
 */
@Composable
internal fun WalkShareBoxControls(
    selectedWidget: WalkShareWidget?,
    layout: WalkShareLayout,
    canvasHeightDp: Double,
    onAction: (WalkShareAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val bottomClearance = maxOf(
        ControlsMinBottomClearance,
        (canvasHeightDp * WalkShareLayout.WORDMARK_BAND).dp + ControlsWordmarkGap
    )
    AnimatedVisibility(
        visible = selectedWidget != null,
        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
        modifier = modifier
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = bottomClearance)
    ) {
        val widget = selectedWidget ?: return@AnimatedVisibility
        Surface(
            color = ControlsPillSurfaceColor,
            contentColor = Color.White,
            shape = RoundedCornerShape(ControlsCornerRadius),
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            modifier = Modifier.testTag(OpenHikesTestTags.WALK_SHARE_CONTROLS)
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
                    onSelectStyle = { style -> onAction(WalkShareAction.SetBoxStyle(widget, style)) }
                )
                when (widget) {
                    WalkShareWidget.STATS -> FiguresMenuButton(
                        shownStats = layout.shownStats,
                        onToggleStat = { stat -> onAction(WalkShareAction.ToggleStat(stat)) }
                    )
                    WalkShareWidget.ROUTE -> LineColorSegmentedToggle(
                        currentColor = layout.lineColor,
                        onSelectColor = { color -> onAction(WalkShareAction.SetLineColor(color)) }
                    )
                }
            }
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
        SegmentedPillOption(
            label = stringResource(R.string.walk_share_line_color_white),
            isSelected = currentColor == WalkShareLineColor.WHITE,
            onClick = { onSelectColor(WalkShareLineColor.WHITE) },
            modifier = Modifier.testTag(OpenHikesTestTags.walkShareLineColorOption(WalkShareLineColor.WHITE.rawValue))
        )
        SegmentedPillOption(
            label = stringResource(R.string.walk_share_line_color_trail),
            isSelected = currentColor == WalkShareLineColor.TRAIL,
            onClick = { onSelectColor(WalkShareLineColor.TRAIL) },
            modifier = Modifier.testTag(OpenHikesTestTags.walkShareLineColorOption(WalkShareLineColor.TRAIL.rawValue))
        )
    }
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

@Composable
private fun FiguresMenuButton(shownStats: List<WalkShareStat>, onToggleStat: (WalkShareStat) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        FilledTonalButton(
            onClick = { expanded = true },
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = ControlsGroupTrackColor,
                contentColor = Color.White
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = ControlsTouchTargetMin)
                .testTag(OpenHikesTestTags.WALK_SHARE_FIGURES)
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
            onDismiss = { expanded = false },
            onToggleStat = onToggleStat
        )
    }
}

@Composable
private fun FiguresDropdownMenu(
    expanded: Boolean,
    shownStats: List<WalkShareStat>,
    onDismiss: () -> Unit,
    onToggleStat: (WalkShareStat) -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss
    ) {
        for (stat in WalkShareStat.menuOrder) {
            val isOn = stat in shownStats
            val isEnabled = if (isOn) shownStats.size > 1 else shownStats.size < WalkShareStat.MAXIMUM_SHOWN
            DropdownMenuItem(
                text = {
                    Text(
                        text = stringResource(WalkShareFormatting.fullNameRes(stat)),
                        style = MaterialTheme.typography.bodyLarge
                    )
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(WalkShareFormatting.iconRes(stat)),
                        contentDescription = null
                    )
                },
                trailingIcon = if (isOn) {
                    { Icon(painter = painterResource(OpenHikesIcons.Check), contentDescription = null) }
                } else {
                    null
                },
                enabled = isEnabled,
                onClick = { onToggleStat(stat) },
                modifier = Modifier.testTag(OpenHikesTestTags.walkShareFigureOption(stat.rawValue))
            )
        }
    }
}
