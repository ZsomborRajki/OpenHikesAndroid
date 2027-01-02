package app.openhikes.feature.hikes

import android.content.res.Configuration
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryTotals
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * Choosing a month in the Totals chart: by tap, scrub, keys and TalkBack actions, what the
 * readout then says, and what brings the year back.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryMonthChartTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val plot get() = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_PLOT)
    private val readout get() = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_READOUT)
    private val showYear get() = composeRule.onNodeWithTag(OpenHikesTestTags.LIBRARY_MONTH_CHART_SHOW_YEAR)

    private fun setChart(
        totals: LibraryTotals = totals(),
        unit: DistanceUnit = DistanceUnit.METRIC,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        fontScale: Float = 1f,
        widthDp: Int = 380
    ) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalLayoutDirection provides layoutDirection,
                LocalDensity provides Density(density.density, fontScale)
            ) {
                OpenHikesTheme(dynamicColor = false) {
                    LibraryMonthChart(totals = totals, distanceUnit = unit, modifier = Modifier.width(widthDp.dp))
                }
            }
        }
    }

    /** The month's label under the bars, which speaks its figures. */
    private fun monthLabel(description: String) =
        composeRule.onNode(hasContentDescription(description) and isSelectable(), useUnmergedTree = true)

    /** Taps the middle of the column [visualColumn] places from the left edge of the plot. */
    private fun tapColumn(visualColumn: Int) {
        plot.performTouchInput { click(Offset(width * (visualColumn + 0.5f) / 12f, height / 2f)) }
    }

    @Test
    fun aTapChoosesTheMonthAndShowWholeYearOrASecondTapBringsTheYearBack() {
        setChart()
        readout.assertContentDescriptionEquals("Distance: 2026 62.5 km, 2025 34.0 km")
        showYear.assertDoesNotExist()

        tapColumn(4)
        readout.assertContentDescriptionEquals("May: 2026 18.5 km, 2025 12.0 km")
        monthLabel("May: 2026 18.5 km, 2025 12.0 km").assertIsSelected()
        plot.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "May: 2026 18.5 km, 2025 12.0 km")
        )

        showYear.assertIsDisplayed().performClick()
        readout.assertContentDescriptionEquals("Distance: 2026 62.5 km, 2025 34.0 km")
        showYear.assertDoesNotExist()

        tapColumn(1)
        readout.assertContentDescriptionEquals("February: 2026 4.0 km, 2025 2.0 km")
        tapColumn(1)
        readout.assertContentDescriptionEquals("Distance: 2026 62.5 km, 2025 34.0 km")
    }

    @Test
    fun aHorizontalScrubFollowsTheFingerAndTheMonthStaysWhenItLifts() {
        setChart()

        plot.performTouchInput {
            val y = height / 2f
            down(Offset(width * 0.5f / 12f, y))
            moveTo(Offset(width * 2.5f / 12f, y))
            moveTo(Offset(width * 6.5f / 12f, y))
            up()
        }

        readout.assertContentDescriptionEquals("July: 2026 4.0 km, 2025 2.0 km")
        monthLabel("July: 2026 4.0 km, 2025 2.0 km").assertIsSelected()
    }

    @Test
    fun aVerticalDragIsLeftToTheScrollingSheet() {
        val scroll = ScrollState(0)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Column(modifier = Modifier.height(300.dp).verticalScroll(scroll)) {
                    LibraryMonthChart(totals = totals(), distanceUnit = DistanceUnit.METRIC)
                    LibraryMonthChart(totals = totals(), distanceUnit = DistanceUnit.METRIC)
                }
            }
        }

        composeRule.onAllNodesWithContentDescription("Monthly hiking distance comparing 2026 and 2025")[0]
            .performTouchInput {
                down(Offset(width * 4.5f / 12f, bottom - 1f))
                moveBy(Offset(0f, -height / 2f))
                moveBy(Offset(0f, -height / 2f))
                up()
            }

        assertThat(scroll.value).isGreaterThan(0)
        // Neither chart took the drag for a scrub.
        composeRule.onAllNodesWithContentDescription("Distance: 2026 62.5 km, 2025 34.0 km").assertCountEquals(2)
    }

    @Test
    fun rightToLeftPutsJanuaryOnTheRightForTouchAndArrowKeys() {
        setChart(layoutDirection = LayoutDirection.Rtl)

        tapColumn(11)
        readout.assertContentDescriptionEquals("January: 2026 4.0 km, 2025 2.0 km")

        plot.requestFocus()
        plot.performKeyInput { pressKey(Key.DirectionLeft) }
        readout.assertContentDescriptionEquals("February: 2026 4.0 km, 2025 2.0 km")
    }

    @Test
    fun arrowKeysStepThroughEveryMonthAndEscapeShowsTheYear() {
        setChart()
        plot.requestFocus()

        plot.performKeyInput { pressKey(Key.DirectionRight) }
        readout.assertContentDescriptionEquals("January: 2026 4.0 km, 2025 2.0 km")
        repeat(11) { plot.performKeyInput { pressKey(Key.DirectionRight) } }
        readout.assertContentDescriptionEquals("December: 2026 4.0 km, 2025 2.0 km")
        // The last month holds rather than wrapping round to January.
        plot.performKeyInput { pressKey(Key.DirectionRight) }
        readout.assertContentDescriptionEquals("December: 2026 4.0 km, 2025 2.0 km")

        plot.performKeyInput { pressKey(Key.Escape) }
        readout.assertContentDescriptionEquals("Distance: 2026 62.5 km, 2025 34.0 km")
        plot.performKeyInput { pressKey(Key.DirectionLeft) }
        readout.assertContentDescriptionEquals("December: 2026 4.0 km, 2025 2.0 km")
    }

    @Test
    fun talkBackActionsReachEveryMonthWithoutADrag() {
        setChart()
        val reached = mutableListOf<String>()

        repeat(12) {
            plot.performCustomAccessibilityActionWithLabel("Next Month")
            reached += readout.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        }

        assertThat(reached.map { it.substringBefore(':') }).containsExactly(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        ).inOrder()
        plot.performCustomAccessibilityActionWithLabel("Previous Month")
        readout.assertContentDescriptionEquals("November: 2026 4.0 km, 2025 2.0 km")
        plot.performCustomAccessibilityActionWithLabel("Show Whole Year")
        readout.assertContentDescriptionEquals("Distance: 2026 62.5 km, 2025 34.0 km")
        // Spoken as the plot's own state, on the node TalkBack is on; no live region queues each month.
        plot.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Distance: 2026 62.5 km, 2025 34.0 km")
        )
        composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion), useUnmergedTree = true)
            .assertCountEquals(0)
        plot.assert(
            SemanticsMatcher("no Show Whole Year action") { node ->
                node.config[SemanticsActions.CustomActions].none { it.label == "Show Whole Year" }
            }
        )
    }

    @Test
    fun aMonthWithNothingWalkedReadsZeroAndAMonthAheadReadsNotYet() {
        // Summed in September 2026: May has nothing walked, and October has not begun.
        setChart(totals = totals(thisYearKm = { month -> if (month == 5) 0.0 else 4.0 }, asOfMonth = 9))

        tapColumn(4)
        readout.assertContentDescriptionEquals("May: 2026 0 m, 2025 12.0 km")
        tapColumn(9)
        readout.assertContentDescriptionEquals("October: 2026 Not yet, 2025 2.0 km")
        monthLabel("October: 2026 Not yet, 2025 2.0 km").assertIsSelected()
    }

    @Test
    fun aLowercaseStandAloneMonthNameOpensTheReadoutAndItsSentenceCapitalized() {
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                setLocale(Locale.forLanguageTag("es"))
            }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                OpenHikesTheme(dynamicColor = false) {
                    LibraryMonthChart(totals = totals(), distanceUnit = DistanceUnit.METRIC)
                }
            }
        }

        tapColumn(4)

        val spoken = readout.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertThat(spoken.substringBefore(':')).isEqualTo("Mayo")
        composeRule.onNodeWithText("Mayo", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun theScaleIsInTheLanguagesNumberFormat() {
        assertThat(chartScaleLabel(2_000.0, DistanceUnit.METRIC, Locale.US)).isEqualTo("2,000 km")
        assertThat(chartScaleLabel(2_000.0, DistanceUnit.METRIC, Locale.GERMANY)).isEqualTo("2.000 km")
        assertThat(chartScaleLabel(20.0, DistanceUnit.IMPERIAL, Locale.US)).isEqualTo("20 mi")
    }

    @Test
    fun withNoOutingsLastYearOnlyThisYearIsReadOut() {
        setChart(totals = totals(lastYearKm = { 0.0 }, lastYearOutings = 0))

        readout.assertContentDescriptionEquals("Distance: 2026 62.5 km")
        tapColumn(4)
        readout.assertContentDescriptionEquals("May: 2026 18.5 km")
        monthLabel("May: 2026 18.5 km").assertIsSelected()
    }

    @Test
    fun theChosenMonthStaysThroughAChangeOfUnitsOrHikesAndClearsForANewYear() {
        var totals by mutableStateOf(totals())
        var unit by mutableStateOf(DistanceUnit.METRIC)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LibraryMonthChart(totals = totals, distanceUnit = unit)
            }
        }

        tapColumn(4)
        unit = DistanceUnit.IMPERIAL
        readout.assertContentDescriptionEquals("May: 2026 11.5 mi, 2025 7.5 mi")

        totals = totals(thisYearKm = { month -> if (month == 5) 20.0 else 4.0 })
        readout.assertContentDescriptionEquals("May: 2026 12.4 mi, 2025 7.5 mi")

        totals = totals(year = 2027)
        readout.assertContentDescriptionEquals("Distance: 2027 38.8 mi, 2026 21.1 mi")
        showYear.assertDoesNotExist()
    }

    @Test
    fun theChosenMonthSurvivesRecreationAsWhenTheWindowIsResized() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            OpenHikesTheme(dynamicColor = false) {
                LibraryMonthChart(totals = totals(), distanceUnit = DistanceUnit.METRIC)
            }
        }
        tapColumn(4)

        restoration.emulateSavedInstanceStateRestore()

        readout.assertContentDescriptionEquals("May: 2026 18.5 km, 2025 12.0 km")
    }

    @Test
    fun atDoubleTextSizeInANarrowSidePanelAMonthIsStillChosenAndCleared() {
        setChart(fontScale = 2f, widthDp = 300)

        tapColumn(4)
        readout.assertContentDescriptionEquals("May: 2026 18.5 km, 2025 12.0 km")
        readout.assertIsDisplayed()
        showYear.assertIsDisplayed()
        val bounds = showYear.fetchSemanticsNode().boundsInRoot
        with(composeRule.density) {
            assertThat(bounds.width).isAtLeast(48.dp.toPx() - 1f)
            assertThat(bounds.height).isAtLeast(48.dp.toPx() - 1f)
        }
        showYear.performSemanticsAction(SemanticsActions.OnClick)
        readout.assertContentDescriptionEquals("Distance: 2026 62.5 km, 2025 34.0 km")
    }

    @Test
    fun monthIndexAtSplitsThePlotIntoEqualColumnsMirroredRightToLeft() {
        assertThat(monthIndexAt(0f, 120f, 12, isRtl = false)).isEqualTo(0)
        assertThat(monthIndexAt(45f, 120f, 12, isRtl = false)).isEqualTo(4)
        assertThat(monthIndexAt(119.9f, 120f, 12, isRtl = false)).isEqualTo(11)
        assertThat(monthIndexAt(-30f, 120f, 12, isRtl = false)).isEqualTo(0)
        assertThat(monthIndexAt(500f, 120f, 12, isRtl = false)).isEqualTo(11)
        assertThat(monthIndexAt(0f, 120f, 12, isRtl = true)).isEqualTo(11)
        assertThat(monthIndexAt(45f, 120f, 12, isRtl = true)).isEqualTo(7)
        assertThat(monthIndexAt(10f, 0f, 12, isRtl = false)).isNull()
        assertThat(monthIndexAt(10f, 120f, 0, isRtl = false)).isNull()
    }

    @Suppress("LongParameterList")
    private fun totals(
        year: Int = 2026,
        thisYearKm: (Int) -> Double = { month -> if (month == 5) 18.5 else 4.0 },
        lastYearKm: (Int) -> Double = { month -> if (month == 5) 12.0 else 2.0 },
        lastYearOutings: Int = 4,
        asOfMonth: Int = 12
    ): LibraryTotals {
        fun months(km: (Int) -> Double) = (1..12).map { month ->
            LibraryTotals.MonthDistance(
                monthNumber = month,
                startEpochMillis = month.toLong(),
                endEpochMillis = month + 1L,
                distanceMeters = km(month) * 1_000.0
            )
        }
        val thisYear = months(thisYearKm)
        val lastYear = months(lastYearKm)
        return LibraryTotals(
            year = year,
            previousYear = year - 1,
            thisYear = LibraryTotals.Figures(
                distanceMeters = thisYear.filter { it.monthNumber <= asOfMonth }.sumOf { it.distanceMeters },
                outings = 8,
                trails = 5
            ),
            lastYear = LibraryTotals.Figures(
                distanceMeters = lastYear.sumOf { it.distanceMeters },
                outings = lastYearOutings,
                trails = 3
            ),
            lastYearByNow = LibraryTotals.Figures(
                distanceMeters = lastYear.filter { it.monthNumber <= asOfMonth }.sumOf { it.distanceMeters },
                outings = lastYearOutings,
                trails = 3
            ),
            allTime = LibraryTotals.Figures(),
            monthsThisYear = thisYear,
            monthsLastYear = lastYear,
            longest = null,
            highest = null,
            steepest = null,
            refreshAtEpochMillis = asOfMonth + 1L,
            asOfEpochMillis = asOfMonth.toLong()
        )
    }
}
