package app.openhikes.feature.hikes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryTotals
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

private val ChartCardCornerRadius = 20.dp
private val ChartCardPadding = 16.dp
private val ChartPlotHeight = 160.dp
private val LegendDotSize = 10.dp
private val BarTopCornerRadius = 4.dp
private val ChartGridStrokeWidth = 1.dp
private val FocusRingWidth = 2.dp
private val FocusRingCornerRadius = 8.dp
private val ReadoutMinHeight = 48.dp
private val FigureSpacing = 20.dp
private const val LAST_YEAR_BAR_ALPHA = 0.45f
private const val UNSELECTED_BAR_ALPHA = 0.3f
private const val GRIDLINE_ALPHA = 0.18f
private const val GROUP_INNER_PADDING_FRACTION = 0.12f
private const val PAIR_GAP_FRACTION = 0.08f
private const val MIN_BAR_HEIGHT_PX = 2f
private const val DEFAULT_CEILING = 10.0
private const val NICE_STEP_SMALL = 2.0
private const val NICE_STEP_MID = 5.0
private const val NICE_STEP_LARGE = 10.0
private const val BASE_TEN = 10.0
private const val HALF = 0.5f

/**
 * Grouped monthly distance bar chart comparing [LibraryTotals.year] against
 * [LibraryTotals.previousYear], with a readout over it that names the year's distances or,
 * once a month is chosen, that month's.
 *
 * A tap or a horizontal scrub on the bars chooses the month under the finger; a vertical
 * drag is left to the sheet, because the scrub only claims a pointer that has moved further
 * sideways than the touch slop. The month stays chosen when the finger lifts, so its figures
 * can be read, and goes back to the year through the Show Whole Year button, a second tap on
 * the same month, or Escape. With TalkBack, every month under the bars is its own node that
 * speaks its figures, and the plot carries Previous Month / Next Month / Show Whole Year
 * actions; with a keyboard the plot takes focus and the arrow keys step through the months in
 * the reading direction.
 *
 * The chosen month is the card's own state, saved by month number and dropped when the year
 * changes. It is read only by the readout, the axis labels and the plot, never by the screen,
 * so a scrub recomposes those leaves and redraws the bars, and nothing above the card. It
 * reads no data and moves no map.
 *
 * A month of this year that has not begun reads "Not yet" rather than a zero, and when the
 * hiker walked nothing last year ([LibraryTotals.Figures.outings] of zero) last year is left
 * out of the legend, the readout and every spoken month, as on iOS.
 *
 * [initialSelectedMonth] (a month number) only seeds the first composition, for previews.
 */
@Composable
internal fun LibraryMonthChart(
    totals: LibraryTotals,
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier,
    initialSelectedMonth: Int? = null
) {
    val configuration = LocalConfiguration.current
    val locale = remember(configuration) {
        configuration.locales.get(0) ?: Locale.getDefault()
    }
    val notYet = stringResource(R.string.library_totals_month_not_yet)
    val chartData = remember(totals, distanceUnit, locale, notYet) {
        buildMonthChartData(totals = totals, distanceUnit = distanceUnit, locale = locale, notYet = notYet)
    }
    val yearTitle = stringResource(R.string.library_totals_stat_distance)
    val readouts = monthChartReadouts(chartData = chartData, yearTitle = yearTitle)
    val chartDescription = stringResource(
        R.string.library_totals_chart_description,
        chartData.currentYear,
        chartData.previousYear
    )
    val selectedMonth = rememberSaveable(totals.year) { mutableStateOf(initialSelectedMonth) }
    val selection = remember(selectedMonth, chartData.values) {
        MonthSelection(selectedMonth = selectedMonth, monthNumbers = chartData.values.map { it.monthNumber })
    }

    val colors = MonthChartColors(
        currentYear = MaterialTheme.colorScheme.primary,
        previousYear = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = LAST_YEAR_BAR_ALPHA),
        grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = GRIDLINE_ALPHA),
        focus = MaterialTheme.colorScheme.secondary
    )

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(ChartCardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.LIBRARY_MONTH_CHART)
    ) {
        Column(modifier = Modifier.padding(ChartCardPadding)) {
            MonthChartReadout(
                chartData = chartData,
                readouts = readouts,
                selection = selection,
                colors = colors
            )
            Text(
                text = directionIsolated("${chartData.ceiling.roundToInt()} ${chartData.unitLabel}"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp)
                    .clearAndSetSemantics {}
            )
            MonthBarsPlot(
                chartData = chartData,
                selection = selection,
                colors = colors,
                description = chartDescription,
                readouts = readouts
            )
            Spacer(modifier = Modifier.height(6.dp))
            MonthAxisLabelsRow(values = chartData.values, readouts = readouts, selection = selection)
        }
    }
}

/** What is spoken for the year and for each month, in [MonthChartData.values] order. */
private data class MonthChartReadouts(val year: String, val months: List<String>)

@Composable
private fun monthChartReadouts(chartData: MonthChartData, yearTitle: String): MonthChartReadouts {
    val paired = stringResource(R.string.library_totals_month_description)
    val single = stringResource(R.string.library_totals_month_description_single)
    return remember(chartData, yearTitle, paired, single) {
        fun spoken(title: String, thisYear: String, lastYear: String): String = if (chartData.showsLastYear) {
            String.format(chartData.locale, paired, title, chartData.currentYear, thisYear, chartData.previousYear, lastYear)
        } else {
            String.format(chartData.locale, single, title, chartData.currentYear, thisYear)
        }
        MonthChartReadouts(
            year = spoken(yearTitle, chartData.thisYearSummary, chartData.lastYearSummary),
            months = chartData.values.map { spoken(it.fullName, it.thisYearFormatted, it.lastYearFormatted) }
        )
    }
}

/**
 * The chosen month, kept by month number so a change of units or of the hikes summed keeps the
 * same month chosen. Only leaves read [index].
 */
@Stable
private class MonthSelection(private val selectedMonth: MutableState<Int?>, private val monthNumbers: List<Int>) {
    val count: Int get() = monthNumbers.size

    /** The chosen month's place in the chart, or `null` for the whole year. */
    val index: Int?
        get() = selectedMonth.value?.let { month -> monthNumbers.indexOf(month).takeIf { it >= 0 } }

    fun select(index: Int) {
        selectedMonth.value = monthNumbers.getOrNull(index)
    }

    /** Chooses the month at [index], or goes back to the year when it is already chosen. */
    fun toggle(index: Int) {
        if (this.index == index) clear() else select(index)
    }

    /** Moves by [delta] months, starting from the first or last month when none is chosen. */
    fun step(delta: Int) {
        if (count == 0) return
        val current = index
        val next = when {
            current != null -> (current + delta).coerceIn(0, count - 1)
            delta > 0 -> 0
            else -> count - 1
        }
        select(next)
    }

    fun clear() {
        selectedMonth.value = null
    }
}

private data class MonthChartColors(val currentYear: Color, val previousYear: Color, val grid: Color, val focus: Color)

@Composable
private fun MonthChartReadout(
    chartData: MonthChartData,
    readouts: MonthChartReadouts,
    selection: MonthSelection,
    colors: MonthChartColors
) {
    val index = selection.index
    val entry = index?.let { chartData.values.getOrNull(it) }
    val spoken = if (index != null) readouts.months.getOrNull(index) ?: readouts.year else readouts.year
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = ReadoutMinHeight),
        verticalAlignment = Alignment.Top
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 4.dp)
                .testTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_READOUT)
                .clearAndSetSemantics {
                    contentDescription = spoken
                    liveRegion = LiveRegionMode.Polite
                }
        ) {
            Text(
                text = entry?.fullName ?: stringResource(R.string.library_totals_stat_distance),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FigureSpacing),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                YearFigure(
                    figure = entry?.thisYearFormatted ?: chartData.thisYearSummary,
                    year = chartData.currentYear,
                    color = colors.currentYear,
                    isPrimary = true
                )
                if (chartData.showsLastYear) {
                    YearFigure(
                        figure = entry?.lastYearFormatted ?: chartData.lastYearSummary,
                        year = chartData.previousYear,
                        color = colors.previousYear,
                        isPrimary = false
                    )
                }
            }
        }
        if (index != null) {
            IconButton(
                onClick = selection::clear,
                modifier = Modifier
                    .size(ReadoutMinHeight)
                    .testTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_SHOW_YEAR)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Close),
                    contentDescription = stringResource(R.string.library_totals_show_year)
                )
            }
        }
    }
}

/** One year's figure: the distance, and under it the year beside a dot in its bars' color. */
@Composable
private fun YearFigure(figure: String, year: String, color: Color, isPrimary: Boolean) {
    Column {
        Text(
            text = directionIsolated(figure),
            style = if (isPrimary) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            color = if (isPrimary) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(LegendDotSize)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = year,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MonthAxisLabelsRow(values: List<MonthBarValues>, readouts: MonthChartReadouts, selection: MonthSelection) {
    val selectedIndex = selection.index
    Row(modifier = Modifier.fillMaxWidth()) {
        values.forEachIndexed { index, entry ->
            val isSelected = index == selectedIndex
            val monthDescription = readouts.months[index]
            Text(
                text = entry.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (isSelected) FontWeight.Bold else null,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {
                        contentDescription = monthDescription
                        selected = isSelected
                    }
            )
        }
    }
}

/**
 * The bars, and the one place a month is chosen by touch, keys or accessibility actions. The
 * chosen month and focus are read in the draw phase; the leaf itself recomposes only for the
 * spoken state, which changes once per month crossed.
 */
@Composable
private fun MonthBarsPlot(
    chartData: MonthChartData,
    selection: MonthSelection,
    colors: MonthChartColors,
    description: String,
    readouts: MonthChartReadouts
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val count = chartData.values.size
    var isFocused by remember { mutableStateOf(false) }
    val selectedIndex = selection.index
    val previousLabel = stringResource(R.string.library_totals_previous_month)
    val nextLabel = stringResource(R.string.library_totals_next_month)
    val showYearLabel = stringResource(R.string.library_totals_show_year)
    val actions = buildList {
        add(
            CustomAccessibilityAction(previousLabel) {
                selection.step(-1)
                true
            }
        )
        add(
            CustomAccessibilityAction(nextLabel) {
                selection.step(1)
                true
            }
        )
        if (selectedIndex != null) {
            add(
                CustomAccessibilityAction(showYearLabel) {
                    selection.clear()
                    true
                }
            )
        }
    }
    val spokenState = selectedIndex?.let { readouts.months.getOrNull(it) }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(ChartPlotHeight)
            .pointerInput(selection, count, isRtl) {
                detectTapGestures { offset ->
                    monthIndexAt(offset.x, size.width.toFloat(), count, isRtl)?.let(selection::toggle)
                }
            }
            .pointerInput(selection, count, isRtl) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        monthIndexAt(offset.x, size.width.toFloat(), count, isRtl)?.let(selection::select)
                    }
                ) { change, _ ->
                    change.consume()
                    monthIndexAt(change.position.x, size.width.toFloat(), count, isRtl)?.let(selection::select)
                }
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val forward = if (isRtl) Key.DirectionLeft else Key.DirectionRight
                val backward = if (isRtl) Key.DirectionRight else Key.DirectionLeft
                val delta = when (event.key) {
                    forward -> 1
                    backward -> -1
                    else -> 0
                }
                when {
                    delta != 0 -> {
                        selection.step(delta)
                        true
                    }
                    event.key == Key.Escape && selection.index != null -> {
                        selection.clear()
                        true
                    }
                    else -> false
                }
            }
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .semantics {
                contentDescription = description
                spokenState?.let { stateDescription = it }
                customActions = actions
            }
            .testTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_PLOT)
    ) {
        drawMonthBars(
            chartData = chartData,
            selectedIndex = selection.index,
            colors = colors,
            isRtl = isRtl
        )
        if (isFocused) {
            val ring = FocusRingWidth.toPx()
            drawRoundRect(
                color = colors.focus,
                topLeft = Offset(ring / 2f, ring / 2f),
                size = Size(size.width - ring, size.height - ring),
                cornerRadius = CornerRadius(FocusRingCornerRadius.toPx()),
                style = Stroke(width = ring)
            )
        }
    }
}

/**
 * Lets a figure such as "11.8 mi" take the direction of its own first letter in a right-to-left
 * layout, where its leading digits would otherwise let the bidi algorithm put the unit first.
 */
private fun directionIsolated(text: String): String = "\u2068$text\u2069"

/** The month under [x] in a plot [width] wide of [count] equal columns, mirrored right to left. */
internal fun monthIndexAt(x: Float, width: Float, count: Int, isRtl: Boolean): Int? {
    if (count <= 0 || width <= 0f) return null
    val column = floor(x / (width / count)).toInt().coerceIn(0, count - 1)
    return if (isRtl) count - 1 - column else column
}

private fun DrawScope.drawMonthBars(
    chartData: MonthChartData,
    selectedIndex: Int?,
    colors: MonthChartColors,
    isRtl: Boolean
) {
    val strokePx = ChartGridStrokeWidth.toPx()
    val cornerPx = BarTopCornerRadius.toPx()
    val chartHeight = size.height
    val chartWidth = size.width
    val midY = chartHeight * HALF

    drawLine(colors.grid, Offset(0f, 0f), Offset(chartWidth, 0f), strokeWidth = strokePx)
    drawLine(colors.grid, Offset(0f, midY), Offset(chartWidth, midY), strokeWidth = strokePx)
    drawLine(colors.grid, Offset(0f, chartHeight), Offset(chartWidth, chartHeight), strokeWidth = strokePx)

    val values = chartData.values
    if (values.isEmpty() || chartData.ceiling <= 0.0) return
    val slotWidth = chartWidth / values.size
    val innerPadding = slotWidth * GROUP_INNER_PADDING_FRACTION
    val pairGap = slotWidth * PAIR_GAP_FRACTION
    val barWidth = ((slotWidth - innerPadding * 2f - pairGap) / 2f).coerceAtLeast(1f)

    values.forEachIndexed { index, entry ->
        val alpha = if (selectedIndex == null || selectedIndex == index) 1f else UNSELECTED_BAR_ALPHA
        // Laid out left to right, then mirrored, so last year stays on the leading side.
        val leadingLeft = index * slotWidth + innerPadding
        val trailingLeft = leadingLeft + barWidth + pairGap
        fun mirrored(left: Float) = if (isRtl) chartWidth - left - barWidth else left
        if (chartData.showsLastYear) {
            drawTopRoundedBar(
                geometry = BarGeometry(mirrored(leadingLeft), barWidth, chartHeight, cornerPx),
                value = entry.lastYear,
                ceiling = chartData.ceiling,
                color = colors.previousYear.copy(alpha = colors.previousYear.alpha * alpha)
            )
        }
        drawTopRoundedBar(
            geometry = BarGeometry(mirrored(trailingLeft), barWidth, chartHeight, cornerPx),
            value = entry.thisYear,
            ceiling = chartData.ceiling,
            color = colors.currentYear.copy(alpha = colors.currentYear.alpha * alpha)
        )
    }
}

private fun DrawScope.drawTopRoundedBar(geometry: BarGeometry, value: Double, ceiling: Double, color: Color) {
    if (value <= 0.0) return
    val ratio = (value / ceiling).toFloat().coerceIn(0f, 1f)
    val barHeight = max(MIN_BAR_HEIGHT_PX, geometry.chartHeight * ratio)
    val top = (geometry.chartHeight - barHeight).coerceAtLeast(0f)
    val clampedRadius = geometry.cornerPx.coerceAtMost(barHeight / 2f).coerceAtMost(geometry.width / 2f)
    val corner = CornerRadius(clampedRadius, clampedRadius)
    val path = Path().apply {
        addRoundRect(
            RoundRect(
                rect = Rect(offset = Offset(geometry.left, top), size = Size(geometry.width, barHeight)),
                topLeft = corner,
                topRight = corner,
                bottomRight = CornerRadius.Zero,
                bottomLeft = CornerRadius.Zero
            )
        )
    }
    drawPath(path = path, color = color)
}

private fun buildMonthChartData(
    totals: LibraryTotals,
    distanceUnit: DistanceUnit,
    locale: Locale,
    notYet: String
): MonthChartData {
    val values = totals.monthColumns.map { column ->
        val month = Month.of(column.monthNumber)
        val lastMeters = column.lastYear?.distanceMeters ?: 0.0
        val thisMeters = column.thisYear?.distanceMeters ?: 0.0
        val thisYearHasBegun = column.thisYear?.let(totals::hasBegun) ?: false
        MonthBarValues(
            monthNumber = column.monthNumber,
            label = month.getDisplayName(TextStyle.NARROW_STANDALONE, locale),
            fullName = month.getDisplayName(TextStyle.FULL_STANDALONE, locale),
            lastYear = HikeMetricsFormatter.distanceInMajorUnit(lastMeters, distanceUnit),
            thisYear = HikeMetricsFormatter.distanceInMajorUnit(thisMeters, distanceUnit),
            lastYearFormatted = HikeMetricsFormatter.formatDistance(lastMeters, distanceUnit, locale),
            thisYearFormatted = if (thisYearHasBegun) {
                HikeMetricsFormatter.formatDistance(thisMeters, distanceUnit, locale)
            } else {
                notYet
            }
        )
    }
    val showsLastYear = totals.lastYear.outings > 0
    val peak = values.maxOfOrNull { if (showsLastYear) max(it.thisYear, it.lastYear) else it.thisYear } ?: 0.0
    return MonthChartData(
        values = values,
        ceiling = niceChartCeiling(peak),
        unitLabel = HikeMetricsFormatter.majorDistanceUnitLabel(distanceUnit),
        currentYear = totals.year.toString(),
        previousYear = totals.previousYear.toString(),
        showsLastYear = showsLastYear,
        thisYearSummary = HikeMetricsFormatter.formatDistance(totals.thisYear.distanceMeters, distanceUnit, locale),
        lastYearSummary = HikeMetricsFormatter.formatDistance(totals.lastYear.distanceMeters, distanceUnit, locale),
        locale = locale
    )
}

internal fun niceChartCeiling(peak: Double): Double {
    if (!peak.isFinite() || peak <= 0.0) return DEFAULT_CEILING
    val magnitude = BASE_TEN.pow(floor(log10(peak)))
    val normalized = peak / magnitude
    val niceFactor = when {
        normalized <= 1.0 -> 1.0
        normalized <= NICE_STEP_SMALL -> NICE_STEP_SMALL
        normalized <= NICE_STEP_MID -> NICE_STEP_MID
        else -> NICE_STEP_LARGE
    }
    return ceil(niceFactor * magnitude)
}

private data class MonthChartData(
    val values: List<MonthBarValues>,
    val ceiling: Double,
    val unitLabel: String,
    val currentYear: String,
    val previousYear: String,
    /** Whether last year had any outing; with none it is left out of the chart, as on iOS. */
    val showsLastYear: Boolean,
    val thisYearSummary: String,
    val lastYearSummary: String,
    val locale: Locale
)

private data class MonthBarValues(
    val monthNumber: Int,
    val label: String,
    val fullName: String,
    val lastYear: Double,
    val thisYear: Double,
    val lastYearFormatted: String,
    val thisYearFormatted: String
)

private data class BarGeometry(val left: Float, val width: Float, val chartHeight: Float, val cornerPx: Float)
