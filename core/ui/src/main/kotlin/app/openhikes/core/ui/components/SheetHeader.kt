package app.openhikes.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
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
 * The most of the window's height the whole header, its chip row included, may take while the
 * title is shortened. A landscape phone (800×400dp) leaves its side panel about 310dp; at 200% text
 * an uncapped hike name took all of it, leaving the screen's own list 0dp. Capped, the header keeps
 * at most 180dp there (one line of title at 200%, two at normal size), and on a portrait phone it
 * still has room for six lines at 200%. The title always keeps at least one line.
 */
private const val HEADER_MAX_WINDOW_HEIGHT_FRACTION = 0.45f

/**
 * TalkBack reads Back, the title and the subtitle first, in reading order, then the screen's
 * actions, then Close, then the chip row, whichever way the header is laid out. Read by position
 * alone, a one-row header put the actions before the subtitle and a stacked one put Close before
 * the actions.
 */
private const val ACTIONS_TRAVERSAL_INDEX = 1f
private const val CLOSE_TRAVERSAL_INDEX = 2f
private const val CONTEXT_ACTIONS_TRAVERSAL_INDEX = 3f

/** The whole title in the dialog a tap on a shortened title opens. */
internal const val SHEET_HEADER_WHOLE_TITLE_TAG = "sheet-header-whole-title"

private const val NAVIGATION_SLOT = 0
private const val TITLE_SLOT = 1
private const val SUBTITLE_SLOT = 2
private const val ACTIONS_SLOT = 3
private const val CONTEXT_ACTIONS_SLOT = 4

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
 * The title stays on one line beside the [actions] when it fits there, and otherwise takes a second
 * line beside them. When two lines are not enough, a word would not fit, or the text is large (at
 * 200% *Start Hike* and Close left a hike's name six letters), the actions move to a row of their
 * own under the title and subtitle, and the title wraps beside the Close or Back button alone. The
 * choice depends only on widths, so it never changes while a sheet is dragged. Wherever the title
 * wraps beside that button alone, the button keeps its 48dp target on the title's first line, and
 * TalkBack reads the header in one order either way: Back, title, subtitle, actions, Close, chips.
 *
 * The screen's own content sits under the header, usually in a list pinned below it, so the header
 * never takes more than [HEADER_MAX_WINDOW_HEIGHT_FRACTION] of the window's height: a title that
 * would push it past that ends in an ellipsis after the lines that fit, and always keeps one. Only a
 * long name at large text in a short window (a landscape phone) is shortened. TalkBack still reads
 * the whole title, and tapping it shows the whole title in a dialog. Shown in place, a hike's
 * longest name at 200% was taller than a landscape side panel, so its end was cut all the same and
 * the screen's content was 0dp again. The cap is taken
 * from the window, not from the height the header is given, so a title does not grow and shrink as
 * the sheet is dragged.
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
    var isWholeTitleShown by rememberSaveable(title) { mutableStateOf(false) }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    // An unknown window size (0) leaves the title uncapped rather than cutting it to one line.
    val maxHeaderHeight = if (windowHeight <= 0) {
        Constraints.Infinity
    } else {
        (windowHeight * HEADER_MAX_WINDOW_HEIGHT_FRACTION).toInt()
    }
    val measurePolicy = remember(isBack, maxHeaderHeight) {
        SheetHeaderMeasurePolicy(isBack = isBack, maxHeaderHeight = maxHeaderHeight)
    }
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
            {
                SheetHeaderTitle(
                    title = title,
                    titleTestTag = titleTestTag,
                    onShowWholeTitle = { isWholeTitleShown = true }
                )
            },
            { Column { subtitle?.invoke() } },
            { SheetHeaderActions(actions = actions) },
            { SheetHeaderContextActions(actions = contextActions) }
        ),
        measurePolicy = measurePolicy,
        modifier = modifier
            .fillMaxWidth()
            .semantics { isTraversalGroup = true }
    )
    if (isWholeTitleShown) {
        SheetHeaderWholeTitleDialog(title = title, onDismiss = { isWholeTitleShown = false })
    }
}

/**
 * The screen's own actions, read after the title and subtitle wherever they are laid out. They wrap
 * where they do not fit on one line, so large text in a narrow panel never shortens a button's words.
 */
@Composable
private fun SheetHeaderActions(actions: @Composable RowScope.() -> Unit) {
    FlowRow(
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HeaderItemSpacing),
        modifier = Modifier.semantics {
            isTraversalGroup = true
            traversalIndex = ACTIONS_TRAVERSAL_INDEX
        },
        content = { actions() }
    )
}

/** The chip row under the header, read last. Always one node, empty when there are no chips. */
@Composable
private fun SheetHeaderContextActions(actions: SheetContextActions) {
    Box(
        modifier = Modifier.semantics {
            isTraversalGroup = true
            traversalIndex = CONTEXT_ACTIONS_TRAVERSAL_INDEX
        }
    ) {
        SheetContextActionRow(actions = actions)
    }
}

/**
 * Lays the header out as one row (Back, title, actions, Close) while the title fits beside the
 * actions, and otherwise gives the title the first row and moves the actions under it, with the
 * chip row beneath either way. The title is given only the height left under [maxHeaderHeight].
 * The intrinsic sizes follow the same plan as [measure]. See [SheetHeader].
 */
private class SheetHeaderMeasurePolicy(private val isBack: Boolean, private val maxHeaderHeight: Int) :
    MultiContentMeasurePolicy {
    override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
        val insets = insets()
        val navigation = measurables[NAVIGATION_SLOT].first().measure(Constraints())
        val title = measurables[TITLE_SLOT].first()
        val roomAfterNavigation = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - insets.horizontal - navigation.width - insets.spacing).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }
        val actions = measurables[ACTIONS_SLOT].first().measure(Constraints(maxWidth = roomAfterNavigation))
        val contextActions = measurables[CONTEXT_ACTIONS_SLOT].first().measure(
            Constraints(maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity)
        )
        val actionsSpace = if (actions.width > 0) actions.width + insets.spacing else 0
        val stacked = constraints.hasBoundedWidth &&
            isStacked(title, roomAfterNavigation = roomAfterNavigation, actionsSpace = actionsSpace)
        val titleWidth = when {
            stacked -> roomAfterNavigation
            constraints.hasBoundedWidth -> (roomAfterNavigation - actionsSpace).coerceAtLeast(0)
            else -> title.maxIntrinsicWidth(Constraints.Infinity)
        }
        // Asked before the title is measured: the height of one line of it.
        val lineHeight = title.minIntrinsicHeight(Constraints.Infinity)
        val subtitle = measurables[SUBTITLE_SLOT].first().measure(Constraints(maxWidth = titleWidth))
        val sizes = HeaderSizes(
            navigationHeight = navigation.height,
            lineHeight = lineHeight,
            subtitleHeight = subtitle.height,
            actionsHeight = actions.height,
            actionsGap = if (actions.width > 0) insets.spacing else 0,
            contextActionsHeight = contextActions.height,
            stacked = stacked
        )
        val titleMaxHeight = sizes.titleMaxHeight(insets, maxHeaderHeight)
        val placedTitle = title.measure(Constraints(maxWidth = titleWidth, maxHeight = titleMaxHeight))
        val header = HeaderPlaceables(navigation, placedTitle, subtitle, actions, contextActions)
        val rowWidth = if (stacked) {
            constraints.maxWidth
        } else {
            constraints.constrainWidth(
                insets.horizontal + navigation.width + insets.spacing + titleWidth + actionsSpace
            )
        }
        val width = maxOf(rowWidth, constraints.constrainWidth(contextActions.width))
        val height = constraints.constrainHeight(sizes.headerHeight(insets, placedTitle.height))
        return layout(width, height) {
            if (stacked) {
                placeActionsUnderTitle(header, sizes, insets, width)
            } else {
                placeInOneRow(header, sizes, insets, width, titleWidth)
            }
            contextActions.placeRelative(0, sizes.rowsHeight(insets, placedTitle.height))
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(
        measurables: List<List<IntrinsicMeasurable>>,
        width: Int
    ): Int = intrinsicHeight(measurables, width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurables: List<List<IntrinsicMeasurable>>,
        width: Int
    ): Int = intrinsicHeight(measurables, width)

    /** The narrowest the header gets without cutting a word: the title then wraps above the actions. */
    override fun IntrinsicMeasureScope.minIntrinsicWidth(
        measurables: List<List<IntrinsicMeasurable>>,
        height: Int
    ): Int {
        val insets = insets()
        val navigationWidth = measurables[NAVIGATION_SLOT].first().maxIntrinsicWidth(Constraints.Infinity)
        val titleWidth = measurables[TITLE_SLOT].first().minIntrinsicWidth(Constraints.Infinity)
        val actionsWidth = measurables[ACTIONS_SLOT].first().minIntrinsicWidth(Constraints.Infinity)
        return insets.horizontal + navigationWidth + insets.spacing + maxOf(titleWidth, actionsWidth)
    }

    /** The width at which the title and actions share one line, or the chip row's, if wider. */
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<List<IntrinsicMeasurable>>,
        height: Int
    ): Int {
        val insets = insets()
        val navigationWidth = measurables[NAVIGATION_SLOT].first().maxIntrinsicWidth(Constraints.Infinity)
        val titleWidth = measurables[TITLE_SLOT].first().maxIntrinsicWidth(Constraints.Infinity)
        val actionsWidth = measurables[ACTIONS_SLOT].first().maxIntrinsicWidth(Constraints.Infinity)
        val actionsSpace = if (actionsWidth > 0) actionsWidth + insets.spacing else 0
        val rowWidth = insets.horizontal + navigationWidth + insets.spacing + titleWidth + actionsSpace
        val contextActionsWidth = measurables[CONTEXT_ACTIONS_SLOT].first().maxIntrinsicWidth(Constraints.Infinity)
        return maxOf(rowWidth, contextActionsWidth)
    }

    /** The height [measure] lays the header out at for [width], worked out from intrinsic sizes. */
    private fun IntrinsicMeasureScope.intrinsicHeight(measurables: List<List<IntrinsicMeasurable>>, width: Int): Int {
        val insets = insets()
        val navigation = measurables[NAVIGATION_SLOT].first()
        val title = measurables[TITLE_SLOT].first()
        val actions = measurables[ACTIONS_SLOT].first()
        val navigationWidth = navigation.maxIntrinsicWidth(Constraints.Infinity)
        val boundedWidth = width != Constraints.Infinity
        val roomAfterNavigation = if (boundedWidth) {
            (width - insets.horizontal - navigationWidth - insets.spacing).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }
        val actionsWidth = minOf(actions.maxIntrinsicWidth(Constraints.Infinity), roomAfterNavigation)
        val actionsSpace = if (actionsWidth > 0) actionsWidth + insets.spacing else 0
        val stacked = boundedWidth &&
            isStacked(title, roomAfterNavigation = roomAfterNavigation, actionsSpace = actionsSpace)
        val titleWidth = when {
            stacked -> roomAfterNavigation
            boundedWidth -> (roomAfterNavigation - actionsSpace).coerceAtLeast(0)
            else -> title.maxIntrinsicWidth(Constraints.Infinity)
        }
        val lineHeight = title.minIntrinsicHeight(Constraints.Infinity)
        val sizes = HeaderSizes(
            navigationHeight = navigation.minIntrinsicHeight(navigationWidth),
            lineHeight = lineHeight,
            subtitleHeight = measurables[SUBTITLE_SLOT].first().minIntrinsicHeight(titleWidth),
            actionsHeight = if (actionsWidth > 0) actions.minIntrinsicHeight(actionsWidth) else 0,
            actionsGap = if (actionsWidth > 0) insets.spacing else 0,
            contextActionsHeight = measurables[CONTEXT_ACTIONS_SLOT].first().minIntrinsicHeight(width),
            stacked = stacked
        )
        // The title ends after the last whole line that fits under its cap, as [measure] lays it out.
        val wholeTitleHeight = title.minIntrinsicHeight(titleWidth)
        val titleMaxHeight = sizes.titleMaxHeight(insets, maxHeaderHeight)
        val titleHeight = when {
            wholeTitleHeight <= titleMaxHeight -> wholeTitleHeight
            lineHeight <= 0 -> titleMaxHeight
            else -> titleMaxHeight / lineHeight * lineHeight
        }
        return sizes.headerHeight(insets, titleHeight)
    }

    /**
     * Whether the title gets the first row beside Close or Back to itself, with any actions under
     * it: when it does not fit beside the actions, or, with no actions, when it wraps.
     */
    private fun IntrinsicMeasureScope.isStacked(
        title: IntrinsicMeasurable,
        roomAfterNavigation: Int,
        actionsSpace: Int
    ): Boolean = if (actionsSpace > 0) {
        val roomBesideActions = (roomAfterNavigation - actionsSpace).coerceAtLeast(0)
        !title.fitsBeside(roomBesideActions, allowSecondLine = fontScale < LARGE_TEXT_FONT_SCALE)
    } else {
        title.maxIntrinsicWidth(Constraints.Infinity) > roomAfterNavigation
    }

    private fun IntrinsicMeasureScope.insets() = HeaderInsets(
        start = (if (isBack) HeaderEdgePadding else HeaderTitleStartPadding).roundToPx(),
        top = HeaderVerticalPadding.roundToPx(),
        end = HeaderEdgePadding.roundToPx(),
        bottom = HeaderVerticalPadding.roundToPx(),
        spacing = HeaderItemSpacing.roundToPx()
    )

    /** The one-row header: each part centered on the row, the title taking the width left over. */
    private fun Placeable.PlacementScope.placeInOneRow(
        header: HeaderPlaceables,
        sizes: HeaderSizes,
        insets: HeaderInsets,
        width: Int,
        titleWidth: Int
    ) = with(header) {
        val blockHeight = title.height + subtitle.height
        val rowHeight = sizes.rowContentHeight(title.height)
        val titleX = insets.start + if (isBack) navigation.width + insets.spacing else 0
        val titleY = insets.top + Alignment.CenterVertically.align(blockHeight, rowHeight)
        title.placeRelative(titleX, titleY)
        subtitle.placeRelative(titleX, titleY + title.height)
        actions.placeRelative(
            x = titleX + titleWidth + insets.spacing,
            y = insets.top + Alignment.CenterVertically.align(actions.height, rowHeight)
        )
        navigation.placeRelative(
            x = if (isBack) insets.start else width - insets.end - navigation.width,
            y = insets.top + Alignment.CenterVertically.align(navigation.height, rowHeight)
        )
    }

    /**
     * The stacked header: the title and subtitle beside the Close or Back button, which is centered
     * on the title's first line, and any actions on a row of their own beneath, lined up with the
     * title.
     */
    private fun Placeable.PlacementScope.placeActionsUnderTitle(
        header: HeaderPlaceables,
        sizes: HeaderSizes,
        insets: HeaderInsets,
        width: Int
    ) = with(header) {
        val titleX = insets.start + if (isBack) navigation.width + insets.spacing else 0
        val titleY = insets.top + sizes.stackedTitleTop
        title.placeRelative(titleX, titleY)
        subtitle.placeRelative(titleX, titleY + title.height)
        actions.placeRelative(titleX, insets.top + sizes.stackedActionsTop(title.height))
        navigation.placeRelative(
            x = if (isBack) insets.start else width - insets.end - navigation.width,
            y = insets.top + sizes.stackedNavigationTop
        )
    }
}

private class HeaderPlaceables(
    val navigation: Placeable,
    val title: Placeable,
    val subtitle: Placeable,
    val actions: Placeable,
    val contextActions: Placeable
)

private class HeaderInsets(val start: Int, val top: Int, val end: Int, val bottom: Int, val spacing: Int) {
    val horizontal: Int get() = start + end
    val vertical: Int get() = top + bottom
}

/**
 * The heights the header is built from, apart from the title's, which depends on them through its
 * cap. Shared by [SheetHeaderMeasurePolicy.measure] and its intrinsic sizes so the two agree.
 */
private class HeaderSizes(
    val navigationHeight: Int,
    val lineHeight: Int,
    val subtitleHeight: Int,
    val actionsHeight: Int,
    val actionsGap: Int,
    val contextActionsHeight: Int,
    val stacked: Boolean
) {
    private val firstRowHeight = maxOf(navigationHeight, lineHeight)
    val stackedNavigationTop = Alignment.CenterVertically.align(navigationHeight, firstRowHeight)
    val stackedTitleTop = Alignment.CenterVertically.align(lineHeight, firstRowHeight)

    fun stackedActionsTop(titleHeight: Int): Int =
        maxOf(stackedNavigationTop + navigationHeight, stackedTitleTop + titleHeight + subtitleHeight) + actionsGap

    /** The height of the title, subtitle, actions and button, inside the header's padding. */
    fun rowContentHeight(titleHeight: Int): Int = if (stacked) {
        stackedActionsTop(titleHeight) + actionsHeight
    } else {
        maxOf(navigationHeight, titleHeight + subtitleHeight, actionsHeight)
    }

    fun rowsHeight(insets: HeaderInsets, titleHeight: Int): Int = insets.vertical + rowContentHeight(titleHeight)

    fun headerHeight(insets: HeaderInsets, titleHeight: Int): Int =
        rowsHeight(insets, titleHeight) + contextActionsHeight

    /**
     * The tallest the title may be while the header stays within [maxHeaderHeight]: the cap less
     * every part stacked above, under or beside it. Never less than one line.
     */
    fun titleMaxHeight(insets: HeaderInsets, maxHeaderHeight: Int): Int {
        if (maxHeaderHeight == Constraints.Infinity) return Constraints.Infinity
        val stackedParts = if (stacked) stackedTitleTop + actionsGap + actionsHeight else 0
        val others = insets.vertical + subtitleHeight + contextActionsHeight + stackedParts
        return maxOf(maxHeaderHeight - others, lineHeight)
    }
}

/**
 * Whether the title fits in [width] on one line, or, when [allowSecondLine], on two lines without
 * breaking a word.
 */
private fun IntrinsicMeasurable.fitsBeside(width: Int, allowSecondLine: Boolean): Boolean = when {
    maxIntrinsicWidth(Constraints.Infinity) <= width -> true
    !allowSecondLine || minIntrinsicWidth(Constraints.Infinity) > width -> false
    else -> minIntrinsicHeight(width) <= minIntrinsicHeight(Constraints.Infinity) * MAX_TITLE_LINES_BESIDE_ACTIONS
}

/**
 * The title, ending in an ellipsis when the header's height cap shortens it. Only then can it be
 * tapped, to show the whole title in a dialog; TalkBack reads it whole either way.
 */
@Composable
private fun SheetHeaderTitle(title: String, titleTestTag: String?, onShowWholeTitle: () -> Unit) {
    var isShortened by remember(title) { mutableStateOf(false) }
    val toggle = if (isShortened) {
        val label = stringResource(R.string.sheet_header_title_show_whole)
        // No minimum height: it would change the title's intrinsic line height, which decides the
        // layout. Compose already widens a touch on a line shorter than 48dp to that size.
        Modifier.clickable(onClickLabel = label, onClick = onShowWholeTitle)
    } else {
        Modifier
    }
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout -> isShortened = layout.hasVisualOverflow },
        modifier = toggle
            .semantics { heading() }
            .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier)
    )
}

/** The whole of a title the header shortened, scrolling when it is taller than the window allows. */
@Composable
private fun SheetHeaderWholeTitleDialog(title: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.sheet_header_close)) }
        },
        text = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .testTag(SHEET_HEADER_WHOLE_TITLE_TAG)
            )
        }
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
