package app.openhikes.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R

private val HeaderVerticalPadding = 8.dp
private val HeaderEdgePadding = 8.dp

/** Leading inset of a title with no button before it, matching a sheet's 16dp content margin. */
private val HeaderTitleStartPadding = 16.dp
private val HeaderItemSpacing = 4.dp
private val HeaderTouchTarget = 48.dp
private val HeaderCloseCircleSize = 32.dp
private val HeaderCloseIconSize = 20.dp

/**
 * The font scale from which a title that does not fit on one line beside the screen's actions moves
 * them under it rather than taking a second line, the threshold the other large-text layouts use.
 */
private const val LARGE_TEXT_FONT_SCALE = 1.5f
private const val MAX_TITLE_LINES_BESIDE_ACTIONS = 2

/**
 * TalkBack reads Back, the title and the subtitle first, in reading order, then the screen's
 * actions, then Close, whichever way the header is laid out. Read by position alone, a one-row
 * header put the actions before the subtitle and a stacked one put Close before the actions.
 */
private const val ACTIONS_TRAVERSAL_INDEX = 1f
private const val CLOSE_TRAVERSAL_INDEX = 2f

private const val NAVIGATION_SLOT = 0
private const val TITLE_SLOT = 1
private const val SUBTITLE_SLOT = 2
private const val ACTIONS_SLOT = 3

/**
 * Extra trailing inset for a filled button or badge that ends a [SheetHeader]'s actions. Icon
 * buttons carry their own inner padding; a filled shape needs this to line up with the sheet's
 * 16dp content margin instead of crowding the edge.
 */
val SheetHeaderFilledActionEndPadding: Dp = HeaderTitleStartPadding - HeaderEdgePadding

/**
 * How a sheet screen is left, which decides where its button sits.
 */
enum class SheetHeaderNavigation {
    /**
     * A Close button at the trailing edge, for sheets that *show* something over the map: a hike,
     * a trail, a place, a list, settings. This is where Google Maps puts it on its place sheets.
     */
    CLOSE,

    /**
     * A Back arrow at the leading edge, for a step inside a task that has its own outcome: editing
     * a route, drawing a trail, recording. Leaving the screen is then not the same as finishing,
     * so it must not look like a Close button.
     */
    BACK
}

/**
 * The header every sheet screen shares: the title, the button that leaves the screen, any
 * screen-specific [actions] beside it, and the screen's [contextActions] chip row beneath.
 *
 * Both buttons pop one route; [navigation] only picks the affordance. The title is announced as a
 * heading, and [subtitle] sits directly under it for status that belongs to the title (the
 * recording phase).
 *
 * The title is never cut. It stays on one line beside the [actions] when it fits there, and
 * otherwise takes a second line beside them. When two lines are not enough, a word would not fit,
 * or the text is large (at 200% *Start Hike* and Close left a hike's name six letters), the actions
 * move to a row of their own under the title and subtitle, and the title wraps beside the Close or
 * Back button alone. Wherever the title wraps beside that button alone, the button keeps its 48dp
 * target on the title's first line, and TalkBack reads the header in one order either way: Back,
 * title, subtitle, actions, Close.
 *
 * [navigationTestTag] and [titleTestTag] keep each screen's own tags on these leaves, and
 * [navigationDescription] replaces the default *Close* / *Back* label where the screen has a more
 * exact word for it (*Cancel* on a form).
 */
@Composable
fun SheetHeader(
    title: String,
    navigation: SheetHeaderNavigation,
    onNavigate: () -> Unit,
    navigationTestTag: String,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    navigationEnabled: Boolean = true,
    navigationDescription: String? = null,
    contextActions: SheetContextActions = SheetContextActions(),
    subtitle: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val isBack = navigation == SheetHeaderNavigation.BACK
    val measurePolicy = remember(isBack) { SheetHeaderMeasurePolicy(isBack = isBack) }
    Column(modifier = modifier.fillMaxWidth()) {
        Layout(
            contents = listOf(
                {
                    if (isBack) {
                        SheetHeaderBackButton(
                            description = navigationDescription ?: stringResource(R.string.sheet_header_back),
                            testTag = navigationTestTag,
                            enabled = navigationEnabled,
                            onClick = onNavigate
                        )
                    } else {
                        SheetHeaderCloseButton(
                            description = navigationDescription ?: stringResource(R.string.sheet_header_close),
                            testTag = navigationTestTag,
                            enabled = navigationEnabled,
                            onClick = onNavigate
                        )
                    }
                },
                { SheetHeaderTitle(title = title, titleTestTag = titleTestTag) },
                { Column { subtitle?.invoke() } },
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(HeaderItemSpacing),
                        modifier = Modifier.semantics {
                            isTraversalGroup = true
                            traversalIndex = ACTIONS_TRAVERSAL_INDEX
                        },
                        content = actions
                    )
                }
            ),
            measurePolicy = measurePolicy,
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = if (isBack) HeaderEdgePadding else HeaderTitleStartPadding,
                    top = HeaderVerticalPadding,
                    end = HeaderEdgePadding,
                    bottom = HeaderVerticalPadding
                )
                .semantics { isTraversalGroup = true }
        )
        SheetContextActionRow(actions = contextActions)
    }
}

/**
 * Lays the header out as one row (Back, title, actions, Close) while the title fits beside the
 * actions, and otherwise gives the title the first row and moves the actions under it. See
 * [SheetHeader].
 */
private class SheetHeaderMeasurePolicy(private val isBack: Boolean) : MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val spacing = HeaderItemSpacing.roundToPx()
        val navigation = measurables[NAVIGATION_SLOT].first().measure(Constraints(maxHeight = constraints.maxHeight))
        val title = measurables[TITLE_SLOT].first()
        val roomAfterNavigation = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - navigation.width - spacing).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }
        val actions = measurables[ACTIONS_SLOT].first()
            .measure(Constraints(maxWidth = roomAfterNavigation, maxHeight = constraints.maxHeight))
        val actionsSpace = if (actions.width > 0) actions.width + spacing else 0
        val roomBesideActions = (roomAfterNavigation - actionsSpace).coerceAtLeast(0)
        // The title has the first row to itself beside Close or Back when it does not fit beside the
        // actions, or wraps where there are none; the button then sits on its first line.
        val stacked = constraints.hasBoundedWidth &&
            if (actionsSpace > 0) {
                !title.fitsBeside(roomBesideActions, allowSecondLine = fontScale < LARGE_TEXT_FONT_SCALE)
            } else {
                title.maxIntrinsicWidth(Constraints.Infinity) > roomAfterNavigation
            }
        val titleWidth = when {
            stacked -> roomAfterNavigation
            constraints.hasBoundedWidth -> roomBesideActions
            else -> title.maxIntrinsicWidth(Constraints.Infinity)
        }
        // Asked before the title is measured: the height of one line of it, to center the button on.
        val firstLineHeight = if (stacked) title.minIntrinsicHeight(Constraints.Infinity) else 0
        val textConstraints = Constraints(maxWidth = titleWidth, maxHeight = constraints.maxHeight)
        val header = HeaderPlaceables(
            navigation = navigation,
            title = title.measure(textConstraints),
            subtitle = measurables[SUBTITLE_SLOT].first().measure(textConstraints),
            actions = actions
        )
        return if (stacked) {
            placeActionsUnderTitle(header, firstLineHeight, constraints)
        } else {
            placeInOneRow(header, titleWidth, actionsSpace, constraints)
        }
    }

    /** The one-row header: each part centered on the row, the title taking the width left over. */
    private fun MeasureScope.placeInOneRow(
        header: HeaderPlaceables,
        titleWidth: Int,
        actionsSpace: Int,
        constraints: Constraints
    ): MeasureResult = with(header) {
        val spacing = HeaderItemSpacing.roundToPx()
        val blockHeight = title.height + subtitle.height
        val width = constraints.constrainWidth(navigation.width + spacing + titleWidth + actionsSpace)
        val height = constraints.constrainHeight(maxOf(navigation.height, blockHeight, actions.height))
        layout(width, height) {
            val titleX = if (isBack) navigation.width + spacing else 0
            val titleY = Alignment.CenterVertically.align(blockHeight, height)
            title.placeRelative(titleX, titleY)
            subtitle.placeRelative(titleX, titleY + title.height)
            actions.placeRelative(
                x = titleX + titleWidth + spacing,
                y = Alignment.CenterVertically.align(actions.height, height)
            )
            navigation.placeRelative(
                x = if (isBack) 0 else width - navigation.width,
                y = Alignment.CenterVertically.align(navigation.height, height)
            )
        }
    }

    /**
     * The stacked header: the title and subtitle beside the Close or Back button, which is centered
     * on the title's first line, and any actions on a row of their own beneath, lined up with the
     * title.
     */
    private fun MeasureScope.placeActionsUnderTitle(
        header: HeaderPlaceables,
        firstLineHeight: Int,
        constraints: Constraints
    ): MeasureResult = with(header) {
        val spacing = HeaderItemSpacing.roundToPx()
        val firstRowHeight = maxOf(navigation.height, firstLineHeight)
        val navigationY = Alignment.CenterVertically.align(navigation.height, firstRowHeight)
        val titleY = Alignment.CenterVertically.align(firstLineHeight, firstRowHeight)
        val subtitleY = titleY + title.height
        val actionsGap = if (actions.width > 0) spacing else 0
        val actionsY = maxOf(navigationY + navigation.height, subtitleY + subtitle.height) + actionsGap
        val width = constraints.maxWidth
        val height = constraints.constrainHeight(actionsY + actions.height)
        layout(width, height) {
            val titleX = if (isBack) navigation.width + spacing else 0
            title.placeRelative(titleX, titleY)
            subtitle.placeRelative(titleX, subtitleY)
            actions.placeRelative(titleX, actionsY)
            navigation.placeRelative(x = if (isBack) 0 else width - navigation.width, y = navigationY)
        }
    }
}

private class HeaderPlaceables(
    val navigation: Placeable,
    val title: Placeable,
    val subtitle: Placeable,
    val actions: Placeable
)

/**
 * Whether the title fits in [width] on one line, or, when [allowSecondLine], on two lines without
 * breaking a word.
 */
private fun IntrinsicMeasurable.fitsBeside(width: Int, allowSecondLine: Boolean): Boolean = when {
    maxIntrinsicWidth(Constraints.Infinity) <= width -> true
    !allowSecondLine || minIntrinsicWidth(Constraints.Infinity) > width -> false
    else -> minIntrinsicHeight(width) <= minIntrinsicHeight(Constraints.Infinity) * MAX_TITLE_LINES_BESIDE_ACTIONS
}

@Composable
private fun SheetHeaderTitle(title: String, titleTestTag: String?) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .semantics { heading() }
            .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier)
    )
}

@Composable
private fun SheetHeaderBackButton(description: String, testTag: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .defaultMinSize(minWidth = HeaderTouchTarget, minHeight = HeaderTouchTarget)
            .testTag(testTag)
    ) {
        Icon(painter = painterResource(OpenHikesIcons.ArrowBack), contentDescription = description)
    }
}

/**
 * A small neutral circle inside a full 48dp target, so the button reads as part of the sheet's
 * chrome rather than as one of the screen's own actions beside it.
 */
@Composable
private fun SheetHeaderCloseButton(description: String, testTag: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .defaultMinSize(minWidth = HeaderTouchTarget, minHeight = HeaderTouchTarget)
            .semantics { traversalIndex = CLOSE_TRAVERSAL_INDEX }
            .testTag(testTag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(HeaderCloseCircleSize)
                .background(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = CircleShape)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = description,
                modifier = Modifier.size(HeaderCloseIconSize)
            )
        }
    }
}
