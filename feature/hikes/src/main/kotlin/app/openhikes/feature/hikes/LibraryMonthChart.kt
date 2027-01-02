package app.openhikes.feature.hikes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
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
import app.openhikes.core.model.WordsLocale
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

    val colors = monthChartColors()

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
                text = directionIsolated(chartData.scaleLabel),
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
            String.format(
                chartData.locale,
                paired,
                title,
                chartData.currentYear,
                thisYear,
                chartData.previousYear,
                lastYear
            )
        } else {
            String.format(chartData.locale, single, title, chartData.currentYear, thisYear)
        }
        MonthChartReadouts(
            year = spoken(yearTitle, chartData.thisYearSummary, chartData.lastYearSummary),
            months = chartData.values.map { spoken(it.fullName, it.thisYearFormatted, it.lastYearFormatted) }
        )
    }
}

internal data class MonthChartColors(val currentYear: Color, val previousYear: Color, val grid: Color, val focus: Color)

@Composable
internal fun monthChartColors(): MonthChartColors = MonthChartColors(
    currentYear = MaterialTheme.colorScheme.primary,
    previousYear = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = LAST_YEAR_BAR_ALPHA),
    grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = GRIDLINE_ALPHA),
    focus = MaterialTheme.colorScheme.secondary
)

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
                .clearAndSetSemantics { contentDescription = spoken }
        ) {
            Text(
                text = entry?.fullName ?: stringResource(R.string.library_totals_stat_distance),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            ReadoutFigures(chartData = chartData, entry = entry, colors = colors)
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

/** Each year's figure side by side, one over the other once large text leaves no room. */
@Composable
private fun ReadoutFigures(chartData: MonthChartData, entry: MonthBarValues?, colors: MonthChartColors) {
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
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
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
 *
 * What the readout says is this node's state, so TalkBack speaks it as an action or a key
 * changes it, on the node it is already on, and a newer month replaces one not yet spoken. The
 * readout is no live region: that would queue every month a scrub or a held key crosses.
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
    val actions = monthActions(selection = selection, hasSelection = selectedIndex != null)
    val spokenState = selectedIndex?.let { readouts.months.getOrNull(it) } ?: readouts.year

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(ChartPlotHeight)
            .monthPointerInput(selection = selection, count = count, isRtl = isRtl)
            .monthKeys(selection = selection, isRtl = isRtl)
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .semantics {
                contentDescription = description
                stateDescription = spokenState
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
internal fun directionIsolated(text: String): String = "\u2068$text\u2069"

/** Previous Month and Next Month, and Show Whole Year while a month is chosen. */
@Composable
private fun monthActions(selection: MonthSelection, hasSelection: Boolean): List<CustomAccessibilityAction> {
    val previousLabel = stringResource(R.string.library_totals_previous_month)
    val nextLabel = stringResource(R.string.library_totals_next_month)
    val showYearLabel = stringResource(R.string.library_totals_show_year)
    return buildList {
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
        if (hasSelection) {
            add(
                CustomAccessibilityAction(showYearLabel) {
                    selection.clear()
                    true
                }
            )
        }
    }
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
    val words = WordsLocale.of(locale)
    val values = totals.monthColumns.map { column ->
        val month = Month.of(column.monthNumber)
        val lastMeters = column.lastYear?.distanceMeters ?: 0.0
        val thisMeters = column.thisYear?.distanceMeters ?: 0.0
        val thisYearHasBegun = column.thisYear?.let(totals::hasBegun) ?: false
        MonthBarValues(
            monthNumber = column.monthNumber,
            label = month.getDisplayName(TextStyle.NARROW_STANDALONE, words),
            // Most locales' stand-alone names are lowercase ("mayo", "май"); this one opens the
            // readout as its title and the spoken month as its first word.
            fullName = month.getDisplayName(TextStyle.FULL_STANDALONE, words)
                .replaceFirstChar { it.titlecase(words) },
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
    val ceiling = niceChartCeiling(peak)
    return MonthChartData(
        values = values,
        ceiling = ceiling,
        scaleLabel = chartScaleLabel(ceiling, distanceUnit, locale),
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

/** What the top of the chart stands for, such as `2,000 km`: a [ceiling] in the unit's own whole figures. */
internal fun chartScaleLabel(ceiling: Double, distanceUnit: DistanceUnit, locale: Locale): String =
    HikeMetricsFormatter.formatCount(ceiling.roundToInt(), locale) + " " +
        HikeMetricsFormatter.majorDistanceUnitLabel(distanceUnit, locale)

private data class MonthChartData(
    val values: List<MonthBarValues>,
    val ceiling: Double,
    val scaleLabel: String,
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
