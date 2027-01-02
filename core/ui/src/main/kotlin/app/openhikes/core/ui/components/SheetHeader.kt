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
private const val LOWERED_ACTION_SLOT = 5

/** A title's line has at least a sixteenth of its height blank below its lowest letters. */
private const val BLANK_BELOW_LETTERS_DIVISOR = 16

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
 * By default the title can take two lines beside the [actions]. When that would break a word,
 * take a third line or wrap at large text sizes, the actions move under the title and subtitle.
 * The Close or Back button keeps its 48dp target on the title's first line. TalkBack reads Back,
 * title, subtitle, actions, Close and chips in that order either way.
 *
 * [singleLineTitle] keeps the title on one line so a long name leaves room for the content below.
 * At normal text sizes the actions stay beside it if the title has room for a full touch target.
 *
 * The header uses at most [HEADER_MAX_WINDOW_HEIGHT_FRACTION] of the window's height, always
 * keeping at least one title line. Using the window height keeps the title steady as the sheet
 * is dragged. A title shortened by either limit ends in an ellipsis. TalkBack reads it in full,
 * and tapping it shows the whole title in a dialog. A screen that moves the header in and out
 * of a lazy list can supply [onShowWholeTitle] and host [SheetHeaderWholeTitleDialog] itself
 * so the dialog survives the header leaving composition.
 *
 * Where [LocalSheetHidesCutRows] is set, the actions and the chip row are left out while the sheet is too
 * low to show them whole, and a title ends after its last whole line. [loweredAction], the
 * screen's main action in the width of an icon button, then stands beside the title, so that it can be
 * used without raising the sheet.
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
    singleLineTitle: Boolean = false,
    navigationEnabled: Boolean = true,
    navigationDescription: String? = null,
    contextActions: SheetContextActions = SheetContextActions(),
    subtitle: (@Composable () -> Unit)? = null,
    onShowWholeTitle: (() -> Unit)? = null,
    loweredAction: (@Composable () -> Unit)? = null,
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
    val hidesCutRows = LocalSheetHidesCutRows.current
    val measurePolicy = remember(isBack, maxHeaderHeight, singleLineTitle, hidesCutRows) {
        SheetHeaderMeasurePolicy(isBack, maxHeaderHeight, singleLineTitle, hidesCutRows)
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
                    singleLine = singleLineTitle,
                    onShowWholeTitle = onShowWholeTitle ?: { isWholeTitleShown = true }
                )
            },
            { Column { subtitle?.invoke() } },
            { SheetHeaderActions(actions = actions) },
            { SheetHeaderContextActions(actions = contextActions) },
            { if (hidesCutRows && loweredAction != null) SheetHeaderLoweredAction(loweredAction) }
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

/** Stands in for the screen's own actions, and is read where they would be. */
@Composable
private fun SheetHeaderLoweredAction(action: @Composable () -> Unit) {
    Box(
        modifier = Modifier.semantics {
            isTraversalGroup = true
            traversalIndex = ACTIONS_TRAVERSAL_INDEX
        }
    ) {
        action()
    }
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
private class SheetHeaderMeasurePolicy(
    private val isBack: Boolean,
    private val maxHeaderHeight: Int,
    private val singleLineTitle: Boolean,
    private val hidesCutRows: Boolean
) : MultiContentMeasurePolicy {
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
        // Asked before the title is measured: the height of one line of it.
        val lineHeight = title.minIntrinsicHeight(Constraints.Infinity)
        val visibleHeight = if (hidesCutRows) constraints.maxHeight else Constraints.Infinity
        val widthBesideActions = (roomAfterNavigation - actionsSpace).coerceAtLeast(0)
        val stacked = constraints.hasBoundedWidth &&
            (
                isStacked(title, roomAfterNavigation = roomAfterNavigation, actionsSpace = actionsSpace) ||
                    isOneRowCut(measurables, actions, lineHeight, widthBesideActions, visibleHeight - insets.top)
                )
        val titleWidth = titleWidth(title, roomAfterNavigation, actionsSpace, stacked)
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
        val showsActions = showsActions(title, titleWidth, sizes, insets, visibleHeight)
        val lowered = measurables[LOWERED_ACTION_SLOT].firstOrNull()?.takeIf { !showsActions }?.measure(Constraints())
        val loweredSpace = lowered?.let { it.width + insets.spacing } ?: 0
        val titleMaxHeight = sizes.titleMaxHeight(insets, maxHeaderHeight, visibleHeight)
        val placedTitle = title.measure(
            Constraints(maxWidth = (titleWidth - loweredSpace).coerceAtLeast(0), maxHeight = titleMaxHeight)
        )
        val header = HeaderPlaceables(navigation, placedTitle, subtitle, actions.takeIf { showsActions }, lowered)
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
            val rowsHeight = sizes.rowsHeight(insets, placedTitle.height)
            if (rowsHeight + contextActions.height <= visibleHeight) contextActions.placeRelative(0, rowsHeight)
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
        val titleWidth = titleWidth(title, roomAfterNavigation, actionsSpace, stacked)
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
     * Whether the sheet's edge cuts actions beside the title, as where they wrap onto two lines of their own,
     * or the subtitle that wraps in the width they leave. The title then gets its stacked place, without them.
     */
    private fun isOneRowCut(
        measurables: List<List<IntrinsicMeasurable>>,
        actions: Placeable,
        lineHeight: Int,
        titleWidth: Int,
        visibleRowHeight: Int
    ): Boolean = hidesCutRows &&
        actions.width > 0 &&
        maxOf(
            actions.height,
            lineHeight + measurables[SUBTITLE_SLOT].first().minIntrinsicHeight(titleWidth)
        ) > visibleRowHeight

    /** Whether the actions are whole in the [visibleHeight] of the header. See [isOneRowCut] for one row. */
    private fun showsActions(
        title: IntrinsicMeasurable,
        titleWidth: Int,
        sizes: HeaderSizes,
        insets: HeaderInsets,
        visibleHeight: Int
    ): Boolean {
        if (!sizes.stacked || visibleHeight == Constraints.Infinity) return true
        val titleHeight =
            minOf(title.minIntrinsicHeight(titleWidth), sizes.titleMaxHeight(insets, maxHeaderHeight))
        return sizes.stackedActionsBottom(insets, titleHeight) <= visibleHeight
    }

    /** The title's width: all of the first row's room, what the actions leave of it, or its own if unbounded. */
    private fun titleWidth(
        title: IntrinsicMeasurable,
        roomAfterNavigation: Int,
        actionsSpace: Int,
        stacked: Boolean
    ): Int = when {
        roomAfterNavigation == Constraints.Infinity -> title.maxIntrinsicWidth(Constraints.Infinity)
        stacked -> roomAfterNavigation
        else -> (roomAfterNavigation - actionsSpace).coerceAtLeast(0)
    }

    /** Whether the title gets the first row beside Close or Back to itself. */
    private fun IntrinsicMeasureScope.isStacked(
        title: IntrinsicMeasurable,
        roomAfterNavigation: Int,
        actionsSpace: Int
    ): Boolean {
        val width = (roomAfterNavigation - actionsSpace).coerceAtLeast(0)
        return when {
            title.maxIntrinsicWidth(Constraints.Infinity) <= width -> false
            actionsSpace == 0 || fontScale >= LARGE_TEXT_FONT_SCALE -> true
            // A shortened title opens the full name on tap. Leave room for that tap.
            singleLineTitle -> width < HeaderTouchTarget.roundToPx()
            title.minIntrinsicWidth(Constraints.Infinity) > width -> true
            else -> title.minIntrinsicHeight(width) >
                title.minIntrinsicHeight(Constraints.Infinity) * MAX_TITLE_LINES_BESIDE_ACTIONS
        }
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
        actions?.placeRelative(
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
     * title. Actions the sheet's edge would cut are left out, and the lowered action takes its place at
     * the end of the first line.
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
        actions?.placeRelative(titleX, insets.top + sizes.stackedActionsTop(title.height))
        navigation.placeRelative(
            x = if (isBack) insets.start else width - insets.end - navigation.width,
            y = insets.top + sizes.stackedNavigationTop
        )
        loweredAction?.let { action ->
            val end = width - insets.end - if (isBack) 0 else navigation.width + insets.spacing
            action.placeRelative(
                x = end - action.width,
                y = insets.top + Alignment.CenterVertically.align(action.height, sizes.firstRowHeight)
            )
        }
    }
}

private class HeaderPlaceables(
    val navigation: Placeable,
    val title: Placeable,
    val subtitle: Placeable,
    val actions: Placeable?,
    val loweredAction: Placeable?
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
    val firstRowHeight = maxOf(navigationHeight, lineHeight)
    val stackedNavigationTop = Alignment.CenterVertically.align(navigationHeight, firstRowHeight)
    val stackedTitleTop = Alignment.CenterVertically.align(lineHeight, firstRowHeight)

    fun stackedActionsTop(titleHeight: Int): Int =
        maxOf(stackedNavigationTop + navigationHeight, stackedTitleTop + titleHeight + subtitleHeight) + actionsGap

    fun stackedActionsBottom(insets: HeaderInsets, titleHeight: Int): Int =
        insets.top + stackedActionsTop(titleHeight) + actionsHeight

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

    /**
     * The same, where no more than [visibleHeight] of the header shows: as many lines as are whole in it. The
     * last may pass the edge by the blank below its letters, which also takes up the rounding of a line's
     * height to whole pixels, so that two lines made to fit the lowered sheet do on every screen density.
     */
    fun titleMaxHeight(insets: HeaderInsets, maxHeaderHeight: Int, visibleHeight: Int): Int {
        val capped = titleMaxHeight(insets, maxHeaderHeight)
        if (visibleHeight == Constraints.Infinity) return capped
        val above = insets.top + if (stacked) stackedTitleTop else 0
        val whole = visibleHeight - above - subtitleHeight + lineHeight / BLANK_BELOW_LETTERS_DIVISOR
        return minOf(capped, maxOf(whole, lineHeight))
    }
}

/** Only a shortened title is tappable. TalkBack reads it in full either way. */
@Composable
private fun SheetHeaderTitle(title: String, titleTestTag: String?, singleLine: Boolean, onShowWholeTitle: () -> Unit) {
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
        maxLines = if (singleLine) 1 else Int.MAX_VALUE,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout -> isShortened = layout.hasVisualOverflow },
        modifier = toggle
            .semantics { heading() }
            .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier)
    )
}

/** The whole of a title the header shortened, scrolling when it is taller than the window allows. */
@Composable
fun SheetHeaderWholeTitleDialog(title: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    AlertDialog(
        modifier = modifier,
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
