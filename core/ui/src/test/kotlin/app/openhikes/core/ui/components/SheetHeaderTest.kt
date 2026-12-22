package app.openhikes.core.ui.components

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Native graphics measures real glyphs, so a title wraps where it would on a phone.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class SheetHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var hostView: View

    @Test
    fun closeHeaderPutsTheTitleFirstAndTheCloseButtonAtTheTrailingEdge() {
        var closes = 0
        setHeader(navigation = SheetHeaderNavigation.CLOSE, onNavigate = { closes += 1 })

        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)
        val close = bounds(NAVIGATION_TAG)

        assertThat(title.left).isLessThan(action.left)
        assertThat(action.right).isAtMost(close.left)
        assertThat(close.right).isAtMost(HEADER_WIDTH)
        composeRule.onNodeWithTag(NAVIGATION_TAG).assertContentDescriptionEquals("Close").performClick()
        assertThat(closes).isEqualTo(1)
    }

    @Test
    fun backHeaderPutsTheArrowBeforeTheTitleAndActionsAfterIt() {
        var backs = 0
        setHeader(navigation = SheetHeaderNavigation.BACK, onNavigate = { backs += 1 })

        val back = bounds(NAVIGATION_TAG)
        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)

        assertThat(back.right).isAtMost(title.left)
        assertThat(title.right).isAtMost(action.left)
        composeRule.onNodeWithTag(NAVIGATION_TAG).assertContentDescriptionEquals("Back").performClick()
        assertThat(backs).isEqualTo(1)
    }

    @Test
    fun closeButtonKeepsAFullTouchTarget() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE)

        assertFullTouchTarget(bounds(NAVIGATION_TAG))
    }

    @Test
    fun backButtonKeepsAFullTouchTarget() {
        setHeader(navigation = SheetHeaderNavigation.BACK)

        assertFullTouchTarget(bounds(NAVIGATION_TAG))
    }

    @Test
    fun titleThatOverflowsOneLineTakesASecondLineBesideTheActions() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = TWO_LINE_TITLE)

        assertThat(wholeTitleLines()).isEqualTo(2)
        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)
        assertThat(action.left).isAtLeast(title.right)
        assertThat(action.top).isLessThan(title.bottom)
        assertThat(bounds(NAVIGATION_TAG).left).isAtLeast(action.right)
    }

    @Test
    fun titleThatNeedsMoreThanTwoLinesMovesTheActionsUnderItAndKeepsCloseOnTheFirstLine() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = LONG_TITLE)

        composeRule.onNodeWithTag(TITLE_TAG)
            .assertIsDisplayed()
            .assert(SemanticsMatcher("is a heading") { it.config.getOrNull(SemanticsProperties.Heading) != null })
        assertThat(wholeTitleLines()).isAtLeast(2)
        assertActionsUnderTitle()
        val close = bounds(NAVIGATION_TAG)
        assertThat(close.right).isEqualTo(HEADER_WIDTH - HEADER_END_PADDING)
        assertCenteredOnTheTitlesFirstLine(close)
        assertFullTouchTarget(close)
    }

    @Test
    fun titleWithNoActionsWrapsBesideCloseWhichStaysOnItsFirstLine() {
        setContent {
            SheetHeader(
                title = LONG_TITLE,
                navigation = SheetHeaderNavigation.CLOSE,
                onNavigate = {},
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG
            )
        }

        assertThat(wholeTitleLines()).isAtLeast(2)
        val title = bounds(TITLE_TAG)
        val close = bounds(NAVIGATION_TAG)
        assertThat(close.left).isAtLeast(title.right)
        assertCenteredOnTheTitlesFirstLine(close)
        assertFullTouchTarget(close)
    }

    @Test
    fun wordTooWideForTheRoomBesideTheActionsMovesThemUnderTheTitle() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = "Rauschbergbahnrundweg", actionLabel = "Start Hike")

        assertThat(wholeTitleLines()).isEqualTo(1)
        assertActionsUnderTitle()
    }

    @Test
    fun largeTextMovesTheActionsUnderATitleThatWouldOtherwiseTakeTwoLinesBesideThem() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = "Thumsee Loop", fontScale = LARGE_FONT_SCALE)

        assertThat(wholeTitleLines()).isEqualTo(1)
        assertActionsUnderTitle()
        assertFullTouchTarget(bounds(NAVIGATION_TAG))
    }

    @Test
    fun largeTextKeepsTheActionsBesideATitleThatFits() {
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = "Loop", fontScale = LARGE_FONT_SCALE)

        assertThat(wholeTitleLines()).isEqualTo(1)
        assertThat(bounds(ACTION_TAG).left).isAtLeast(bounds(TITLE_TAG).right)
    }

    @Test
    fun backHeaderAtLargeTextMovesTheActionsUnderTheSubtitleInLineWithTheTitle() {
        setRecordingLikeHeader()

        val back = bounds(NAVIGATION_TAG)
        val title = bounds(TITLE_TAG)
        val subtitle = bounds(SUBTITLE_TAG)
        val action = bounds(ACTION_TAG)
        assertThat(wholeTitleLines()).isEqualTo(1)
        assertThat(back.right).isAtMost(title.left)
        assertCenteredOnTheTitlesFirstLine(back)
        assertThat(subtitle.top).isAtLeast(title.bottom)
        assertThat(action.top).isAtLeast(subtitle.bottom)
        assertThat(action.left).isEqualTo(title.left)
        assertThat(bounds(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).top).isAtLeast(action.bottom)
        assertFullTouchTarget(back)
    }

    @Test
    fun closeIsReadAfterTheActionsWhenTheyMoveUnderTheTitle() {
        enableScreenReader()
        setHeader(navigation = SheetHeaderNavigation.CLOSE, title = LONG_TITLE)

        assertActionsUnderTitle()
        assertThat(readingOrder(TITLE_TAG, ACTION_TAG, NAVIGATION_TAG))
            .containsExactly(TITLE_TAG, ACTION_TAG, NAVIGATION_TAG)
            .inOrder()
    }

    @Test
    fun backHeaderReadsTheSubtitleBeforeTheActionsBesideIt() {
        enableScreenReader()
        setRecordingLikeHeader(fontScale = 1f)

        assertThat(bounds(ACTION_TAG).left).isAtLeast(bounds(TITLE_TAG).right)
        assertThat(readingOrder(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG))
            .containsExactly(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG)
            .inOrder()
    }

    @Test
    fun backHeaderIsReadInTheSameOrderWhenTheActionsMoveUnderTheTitle() {
        enableScreenReader()
        setRecordingLikeHeader()

        assertActionsUnderTitle()
        assertThat(readingOrder(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG))
            .containsExactly(NAVIGATION_TAG, TITLE_TAG, SUBTITLE_TAG, ACTION_TAG)
            .inOrder()
    }

    @Test
    fun subtitleSitsUnderTheTitleAndContextActionsUnderTheHeaderRow() {
        setContent {
            SheetHeader(
                title = "Recording",
                navigation = SheetHeaderNavigation.BACK,
                onNavigate = {},
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG,
                contextActions = SheetContextActions(showAddPlace = true),
                subtitle = { Text(text = "Paused", modifier = Modifier.testTag(SUBTITLE_TAG)) }
            )
        }

        val title = bounds(TITLE_TAG)
        val subtitle = bounds(SUBTITLE_TAG)
        val chip = bounds(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON)
        assertThat(subtitle.top).isAtLeast(title.bottom)
        assertThat(subtitle.left).isEqualTo(title.left)
        assertThat(chip.top).isAtLeast(subtitle.bottom)
        assertThat(chip.top).isAtLeast(bounds(NAVIGATION_TAG).bottom)
    }

    @Test
    fun navigationCanBeDisabledAndRelabeledByTheScreen() {
        var cancels = 0
        setContent {
            SheetHeader(
                title = "New Place",
                navigation = SheetHeaderNavigation.BACK,
                onNavigate = { cancels += 1 },
                navigationTestTag = NAVIGATION_TAG,
                navigationEnabled = false,
                navigationDescription = "Cancel"
            )
        }

        composeRule.onNodeWithTag(NAVIGATION_TAG)
            .assertContentDescriptionEquals("Cancel")
            .assertIsNotEnabled()
            .performClick()
        assertThat(cancels).isEqualTo(0)
    }

    /**
     * A landscape phone's side panel (800×400dp, about 312dp tall inside the system bars and the
     * panel's padding) with a long name at 200%: uncapped, the header took all of it and left the
     * hike's own list 0dp.
     */
    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun longTitleAtLargeTextLeavesTheSidePanelsContentAUsableHeight() {
        setSidePanel(title = LONG_HIKE_NAME, fontScale = LARGE_FONT_SCALE)

        val content = bounds(CONTENT_TAG)
        assertThat(content.height).isAtLeast(SIDE_PANEL_HEIGHT / 3)
        assertThat(content.top).isAtMost(400.dp * HEADER_WINDOW_SHARE)
        assertThat(bounds(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).bottom).isAtMost(content.top)
        assertThat(bounds(ACTION_TAG).bottom).isAtMost(content.top)
        assertThat(textLayout(TITLE_TAG).isLineEllipsized(textLayout(TITLE_TAG).lineCount - 1)).isTrue()
        composeRule.onNodeWithTag(TITLE_TAG).assertTextEquals(LONG_HIKE_NAME)
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun tappingAShortenedTitleShowsItWholeInADialogUntilItIsClosed() {
        setSidePanel(title = LONG_HIKE_NAME, fontScale = LARGE_FONT_SCALE)
        val shortenedLines = textLayout(TITLE_TAG).lineCount

        composeRule.onNodeWithTag(TITLE_TAG)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
            .assert(hasClickLabel("Show Whole Title"))
            .performClick()
        composeRule.onNodeWithTag(SHEET_HEADER_WHOLE_TITLE_TAG).assertTextEquals(LONG_HIKE_NAME)
        assertThat(wholeTitleLines(SHEET_HEADER_WHOLE_TITLE_TAG)).isGreaterThan(shortenedLines)
        assertThat(textLayout(TITLE_TAG).lineCount).isEqualTo(shortenedLines)

        composeRule.onNodeWithText("Close").performClick()
        composeRule.onNodeWithTag(SHEET_HEADER_WHOLE_TITLE_TAG).assertDoesNotExist()
        assertThat(bounds(CONTENT_TAG).height).isAtLeast(SIDE_PANEL_HEIGHT / 3)
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun wholeTitleDialogStaysOpenWhenTheActivityIsRecreated() {
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, LARGE_FONT_SCALE)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(HEADER_WIDTH)) {
                        SheetHeader(
                            title = LONG_HIKE_NAME,
                            navigation = SheetHeaderNavigation.CLOSE,
                            onNavigate = {},
                            navigationTestTag = NAVIGATION_TAG,
                            titleTestTag = TITLE_TAG,
                            contextActions = SheetContextActions(showAddPlace = true)
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag(TITLE_TAG).performClick()

        restoration.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithTag(SHEET_HEADER_WHOLE_TITLE_TAG).assertTextEquals(LONG_HIKE_NAME)
    }

    /**
     * The longest title a hike may have, shortened at 200% in a landscape side panel: shown whole in
     * place it was taller than the panel, so its end was still cut and the list was 0dp again.
     */
    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun tappingTheLongestShortenedTitleLeavesTheSidePanelsContentAUsableHeight() {
        setSidePanel(title = LONGEST_TITLE, fontScale = LARGE_FONT_SCALE)

        composeRule.onNodeWithTag(TITLE_TAG).performClick()

        assertThat(bounds(CONTENT_TAG).height).isAtLeast(SIDE_PANEL_HEIGHT / 3)
        composeRule.onNodeWithTag(SHEET_HEADER_WHOLE_TITLE_TAG).assertTextEquals(LONGEST_TITLE)
    }

    @Test
    fun longTitleAtLargeTextStaysWholeOnAPortraitPhone() {
        setSidePanel(title = LONG_HIKE_NAME, fontScale = LARGE_FONT_SCALE, height = 780.dp)

        assertThat(wholeTitleLines()).isAtLeast(3)
        composeRule.onNodeWithTag(TITLE_TAG).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun intrinsicHeightIsTheHeightTheHeaderIsLaidOutAt() {
        val cases = listOf("Thumsee Loop" to 1f, LONG_TITLE to 1f, LONG_HIKE_NAME to LARGE_FONT_SCALE)
        var case by mutableStateOf(cases.first())
        var measuredHeight = 0
        var intrinsicHeight = 0
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, case.second)) {
                OpenHikesTheme(dynamicColor = false) {
                    Column(modifier = Modifier.width(HEADER_WIDTH)) {
                        Box(modifier = Modifier.onSizeChanged { measuredHeight = it.height }) {
                            IntrinsicsHeader(title = case.first, tagSuffix = "measured")
                        }
                        Box(
                            modifier = Modifier
                                .height(IntrinsicSize.Min)
                                .onSizeChanged { intrinsicHeight = it.height }
                        ) {
                            IntrinsicsHeader(title = case.first, tagSuffix = "intrinsic")
                        }
                    }
                }
            }
        }

        for (next in cases) {
            case = next
            composeRule.waitForIdle()
            assertThat(intrinsicHeight).isEqualTo(measuredHeight)
        }
    }

    @Test
    fun maxIntrinsicWidthFitsTheTitleBesideTheActionsOnOneLine() {
        setContent {
            // Scrolling sideways leaves the header's width to its intrinsic size alone.
            Box(modifier = Modifier.horizontalScroll(rememberScrollState()).width(IntrinsicSize.Max)) {
                SheetHeader(
                    title = TWO_LINE_TITLE,
                    navigation = SheetHeaderNavigation.CLOSE,
                    onNavigate = {},
                    navigationTestTag = NAVIGATION_TAG,
                    titleTestTag = TITLE_TAG
                ) {
                    Text(text = "Save", modifier = Modifier.testTag(ACTION_TAG))
                }
            }
        }

        assertThat(wholeTitleLines()).isEqualTo(1)
        assertThat(bounds(ACTION_TAG).left).isAtLeast(bounds(TITLE_TAG).right)
    }

    @Test
    fun actionsThatDoNotFitOnOneLineWrapInsteadOfSqueezingTheLastOne() {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, LARGE_FONT_SCALE)) {
                OpenHikesTheme(dynamicColor = false) {
                    Column {
                        Box(modifier = Modifier.width(NARROW_PANEL_WIDTH)) {
                            SheetHeader(
                                title = "Loop",
                                navigation = SheetHeaderNavigation.CLOSE,
                                onNavigate = {},
                                navigationTestTag = NAVIGATION_TAG
                            ) {
                                FilledTonalButton(onClick = {}, modifier = Modifier.testTag(FIRST_ACTION_TAG)) {
                                    Text("12° Rain")
                                }
                                FilledTonalButton(onClick = {}, modifier = Modifier.testTag(ACTION_TAG)) {
                                    Text("Start Hike")
                                }
                            }
                        }
                        FilledTonalButton(onClick = {}, modifier = Modifier.testTag(ROOMY_ACTION_TAG)) {
                            Text("Start Hike")
                        }
                    }
                }
            }
        }

        val first = bounds(FIRST_ACTION_TAG)
        val second = bounds(ACTION_TAG)
        assertThat(second.top).isAtLeast(first.bottom)
        assertThat(second.left).isEqualTo(first.left)
        assertThat(second.width).isEqualTo(bounds(ROOMY_ACTION_TAG).width)
        assertThat(second.height).isEqualTo(bounds(ROOMY_ACTION_TAG).height)
    }

    private fun setHeader(
        navigation: SheetHeaderNavigation,
        title: String = "Thumsee Loop",
        fontScale: Float = 1f,
        actionLabel: String = "Save",
        onNavigate: () -> Unit = {}
    ) {
        setContent(fontScale = fontScale) {
            SheetHeader(
                title = title,
                navigation = navigation,
                onNavigate = onNavigate,
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG
            ) {
                Text(text = actionLabel, modifier = Modifier.testTag(ACTION_TAG))
            }
        }
    }

    /** The recording sheet's header, 200% by default: Back, a title and phase, and a point count. */
    private fun setRecordingLikeHeader(fontScale: Float = LARGE_FONT_SCALE) {
        setContent(fontScale = fontScale) {
            SheetHeader(
                title = "Live Recording",
                navigation = SheetHeaderNavigation.BACK,
                onNavigate = {},
                navigationTestTag = NAVIGATION_TAG,
                titleTestTag = TITLE_TAG,
                contextActions = SheetContextActions(showAddPlace = true),
                subtitle = { Text(text = "Paused", modifier = Modifier.testTag(SUBTITLE_TAG)) }
            ) {
                Text(text = "64 points", modifier = Modifier.testTag(ACTION_TAG))
            }
        }
    }

    /**
     * The header pinned above a list that takes the rest of a side panel, as hike details lays it
     * out, with *Start Hike* and the *Add Place* chip.
     */
    private fun setSidePanel(title: String, fontScale: Float, height: Dp = SIDE_PANEL_HEIGHT) {
        setContent(fontScale = fontScale) {
            Column(modifier = Modifier.height(height)) {
                SheetHeader(
                    title = title,
                    navigation = SheetHeaderNavigation.CLOSE,
                    onNavigate = {},
                    navigationTestTag = NAVIGATION_TAG,
                    titleTestTag = TITLE_TAG,
                    contextActions = SheetContextActions(showAddPlace = true)
                ) {
                    FilledTonalButton(onClick = {}, modifier = Modifier.testTag(ACTION_TAG)) { Text("Start Hike") }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag(CONTENT_TAG)
                )
            }
        }
    }

    @Composable
    private fun IntrinsicsHeader(title: String, tagSuffix: String) {
        SheetHeader(
            title = title,
            navigation = SheetHeaderNavigation.CLOSE,
            onNavigate = {},
            navigationTestTag = "$NAVIGATION_TAG-$tagSuffix",
            contextActions = SheetContextActions(showAddPlace = true),
            subtitle = { Text(text = "Paused") }
        ) {
            Text(text = "Start Hike")
        }
    }

    private fun hasClickLabel(label: String) = SemanticsMatcher("can be tapped to “$label”") { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private fun setContent(fontScale: Float = 1f, header: @Composable () -> Unit) {
        composeRule.setContent {
            hostView = LocalView.current
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(HEADER_WIDTH)) { header() }
                }
            }
        }
    }

    private fun assertActionsUnderTitle() {
        val title = bounds(TITLE_TAG)
        val action = bounds(ACTION_TAG)
        assertThat(action.top).isAtLeast(title.bottom)
        assertThat(action.left).isEqualTo(title.left)
    }

    /** The title's line count, after checking that its last line ends the title, uncut. */
    private fun wholeTitleLines(tag: String = TITLE_TAG): Int {
        val layout = textLayout(tag)
        val lastLine = layout.lineCount - 1
        assertThat(layout.getLineEnd(lastLine)).isEqualTo(layout.layoutInput.text.length)
        assertThat(layout.isLineEllipsized(lastLine)).isFalse()
        assertThat(layout.didOverflowHeight).isFalse()
        return layout.lineCount
    }

    private fun assertFullTouchTarget(button: DpRect) {
        assertThat(button.width).isAtLeast(MIN_TOUCH_TARGET)
        assertThat(button.height).isAtLeast(MIN_TOUCH_TARGET)
    }

    private fun assertCenteredOnTheTitlesFirstLine(button: DpRect) {
        val firstLineCenter = with(composeRule.density) {
            val layout = textLayout(TITLE_TAG)
            bounds(TITLE_TAG).top + ((layout.getLineTop(0) + layout.getLineBottom(0)) / 2).toDp()
        }
        val buttonCenter = (button.top + button.bottom) / 2
        assertThat(abs(buttonCenter.value - firstLineCenter.value)).isAtMost(1f)
    }

    private fun bounds(tag: String): DpRect = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun textLayout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            ?.invoke(results)
        return results.single()
    }

    /** Turns TalkBack on as far as Compose can tell, so it works out the reading order it would give it. */
    private fun enableScreenReader() {
        val manager = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    /**
     * The order TalkBack reads the nodes tagged [tags] in, from the next-node links Compose hands
     * the screen reader (and repeats under an extra for tests).
     */
    private fun readingOrder(vararg tags: String): List<String> {
        val provider = hostView.accessibilityNodeProvider
        val tagById = tags.associateBy { tag -> composeRule.onNodeWithTag(tag).fetchSemanticsNode().id }
        val next = tagById.keys.associateWith { id ->
            provider.createAccessibilityNodeInfo(id)?.extras?.getInt(TRAVERSAL_BEFORE_EXTRA, -1) ?: -1
        }
        val first = tagById.keys.single { id -> id !in next.values }
        return generateSequence(first) { id -> next.getValue(id).takeIf { it in tagById } }
            .map(tagById::getValue)
            .toList()
    }

    private companion object {
        const val NAVIGATION_TAG = "header-navigation"
        const val TITLE_TAG = "header-title"
        const val ACTION_TAG = "header-action"
        const val FIRST_ACTION_TAG = "header-first-action"
        const val ROOMY_ACTION_TAG = "roomy-action"
        const val SUBTITLE_TAG = "header-subtitle"
        const val CONTENT_TAG = "sheet-content"
        const val TWO_LINE_TITLE = "Thumsee Loop from Bad Reichenhall"
        const val LONG_HIKE_NAME = "Thumsee, Listsee and Höllenbachalm Loop from Bad Reichenhall"
        val LONGEST_TITLE = "Thumsee, Listsee, Höllenbachalm and Nesselgraben ".repeat(3).take(128)
        const val LONG_TITLE = "A very long hike title that cannot possibly fit beside two buttons on a phone"
        const val LARGE_FONT_SCALE = 2f
        const val HEADER_WINDOW_SHARE = 0.45f
        const val TRAVERSAL_BEFORE_EXTRA = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
        val HEADER_WIDTH = 360.dp
        val NARROW_PANEL_WIDTH = 300.dp
        val SIDE_PANEL_HEIGHT = 312.dp
        val HEADER_END_PADDING = 8.dp
        val MIN_TOUCH_TARGET = 48.dp
    }
}
